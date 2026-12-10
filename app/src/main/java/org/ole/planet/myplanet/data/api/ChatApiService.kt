package org.ole.planet.myplanet.data.api

import android.content.Context
import android.util.Log
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import org.ole.planet.myplanet.di.StandardHttpClient
import org.ole.planet.myplanet.model.ChatResponse
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.GsonUtils
import org.ole.planet.myplanet.utils.SecurePrefs
import org.ole.planet.myplanet.utils.UrlUtils
import retrofit2.Response

@Singleton
class ChatApiService @Inject constructor(
    private val apiInterface: ApiInterface,
    @param:ApplicationContext private val context: Context,
    private val dispatcherProvider: DispatcherProvider,
    private val sharedPrefManager: SharedPrefManager,
    @param:StandardHttpClient private val httpClient: OkHttpClient
) {
    private val socketClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .apply { interceptors().clear() }
            .pingInterval(PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    suspend fun fetchAiProviders(): Map<String, Boolean>? {
        val hostUrl = UrlUtils.hostUrl
        if (hostUrl.isBlank()) {
            return null
        }
        return fetchProvidersFrom("${hostUrl}api/chat/providers")
            ?: fetchProvidersFrom("${hostUrl}checkProviders/")
    }

    private suspend fun fetchProvidersFrom(url: String): Map<String, Boolean>? {
        return try {
            val response = apiInterface.checkAiProviders(url)

            if (!response.isSuccessful || response.body() == null) {
                return null
            }

            val responseString = withContext(dispatcherProvider.io) {
                response.body()?.string()
            }
            if (responseString.isNullOrBlank()) {
                return null
            }

            parseProviders(responseString)
        } catch (e: Exception) {
            Log.w("ChatApiService", "Failed to fetch AI providers from: $url", e)
            null
        }
    }

    private fun parseProviders(json: String): Map<String, Boolean>? {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return null
        val obj = root.asJsonObject
        val providers = obj.get("providers")
        if (providers != null && providers.isJsonArray) {
            return providers.asJsonArray
                .filter { it.isJsonObject }
                .mapNotNull { element ->
                    val provider = element.asJsonObject
                    val name = provider.get("name")?.takeIf { it.isJsonPrimitive }?.asString
                    if (name.isNullOrBlank()) return@mapNotNull null
                    val configured = provider.get("configured")
                        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                        ?.asBoolean ?: false
                    name to configured
                }
                .toMap()
        }
        return GsonUtils.gson.fromJson(json, object : TypeToken<Map<String, Boolean>>() {}.type)
    }

    suspend fun sendChatRequest(content: RequestBody): Response<ChatResponse> {
        val hostUrl = UrlUtils.hostUrl
        if (hostUrl.isBlank()) {
            throw IllegalArgumentException("Host URL is not available")
        }
        val auth = userAuthHeader()
        val response = apiInterface.chatGpt("${hostUrl}api/chat", content, auth)
        if (response.code() != HTTP_NOT_FOUND) return response
        return apiInterface.chatGpt(hostUrl, content, auth)
    }

    suspend fun streamChat(data: String, onText: (String) -> Unit): ChatStreamResult {
        val hostUrl = UrlUtils.hostUrl
        if (hostUrl.isBlank()) return ChatStreamResult.Unavailable
        val auth = userAuthHeader() ?: return ChatStreamResult.Unavailable
        val request = try {
            Request.Builder().url("${hostUrl}api/chat").header("Authorization", auth).build()
        } catch (_: IllegalArgumentException) {
            return ChatStreamResult.Unavailable
        }
        val listener = ChatStreamListener(data, onText)
        val socket = socketClient.newWebSocket(request, listener)
        return try {
            withTimeout(STREAM_TIMEOUT_MS) { listener.result.await() }
        } catch (_: TimeoutCancellationException) {
            ChatStreamResult.Failed(ChatStreamListener.REQUEST_FAILED)
        } finally {
            socket.cancel()
        }
    }

    private suspend fun userAuthHeader(): String? = withContext(dispatcherProvider.io) {
        val prefs = sharedPrefManager.rawPreferences
        val name = SecurePrefs.getUserName(context, prefs)
        val password = SecurePrefs.getPassword(context, prefs)
        if (name.isNullOrEmpty() || password.isNullOrEmpty() || name != sharedPrefManager.getUserName()) {
            null
        } else {
            UrlUtils.basicAuthHeader(name, password)
        }
    }

    private companion object {
        const val HTTP_NOT_FOUND = 404
        const val PING_INTERVAL_SECONDS = 20L
        const val STREAM_TIMEOUT_MS = 5 * 60 * 1000L
    }
}

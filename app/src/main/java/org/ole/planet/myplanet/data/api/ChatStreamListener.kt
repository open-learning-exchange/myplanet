package org.ole.planet.myplanet.data.api

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

sealed class ChatStreamResult {
    data class Final(val text: String, val id: String, val rev: String) : ChatStreamResult()
    data class Failed(val message: String) : ChatStreamResult()
    object Unavailable : ChatStreamResult()
}

class ChatStreamListener(
    private val payload: String,
    private val onText: (String) -> Unit
) : WebSocketListener() {
    val result = CompletableDeferred<ChatStreamResult>()
    private val reply = StringBuilder()
    @Volatile private var sent = false

    override fun onOpen(webSocket: WebSocket, response: Response) {
        sent = webSocket.send(payload)
        if (!sent) result.complete(ChatStreamResult.Unavailable)
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        val message = try {
            JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject
        } catch (_: Exception) {
            null
        } ?: return
        when (message.string("type")) {
            "partial" -> {
                val delta = message.string("response") ?: return
                val soFar = synchronized(reply) { reply.append(delta).toString() }
                onText(soFar)
            }
            "final" -> {
                val saved = message.get("couchDBResponse")?.takeIf { it.isJsonObject }?.asJsonObject
                val text = message.string("completionText") ?: synchronized(reply) { reply.toString() }
                result.complete(ChatStreamResult.Final(text, saved?.string("id").orEmpty(), saved?.string("rev").orEmpty()))
                webSocket.close(NORMAL_CLOSURE, null)
            }
            "error" -> {
                result.complete(ChatStreamResult.Failed(message.string("error") ?: REQUEST_FAILED))
                webSocket.close(NORMAL_CLOSURE, null)
            }
        }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(NORMAL_CLOSURE, null)
        endedEarly(reason)
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        endedEarly(reason)
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        endedEarly(t.message)
    }

    private fun endedEarly(reason: String?) {
        result.complete(
            if (sent) ChatStreamResult.Failed(reason?.takeIf { it.isNotBlank() } ?: REQUEST_FAILED)
            else ChatStreamResult.Unavailable
        )
    }

    private fun JsonObject.string(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString

    companion object {
        const val NORMAL_CLOSURE = 1000
        const val REQUEST_FAILED = "Request failed"
    }
}

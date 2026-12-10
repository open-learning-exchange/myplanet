package org.ole.planet.myplanet.data.api

sealed class ChatStreamResult {
    data class Final(val text: String, val id: String, val rev: String) : ChatStreamResult()
    data class Failed(val message: String) : ChatStreamResult()
    object Unavailable : ChatStreamResult()
}

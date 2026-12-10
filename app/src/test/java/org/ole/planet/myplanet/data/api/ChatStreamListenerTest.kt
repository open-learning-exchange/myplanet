package org.ole.planet.myplanet.data.api

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import okhttp3.Response
import okhttp3.WebSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ChatStreamListenerTest {
    private val socket: WebSocket = mockk(relaxed = true) {
        every { send(any<String>()) } returns true
    }
    private val replies = mutableListOf<String>()
    private val listener = ChatStreamListener("""{"content":"hi"}""") { replies += it }

    @Test
    fun `sends the turn on open and passes the reply so far`() {
        listener.onOpen(socket, mockk<Response>())
        listener.onMessage(socket, """{"type":"partial","response":"Hel"}""")
        listener.onMessage(socket, """{"type":"partial","response":"lo"}""")

        verify { socket.send("""{"content":"hi"}""") }
        assertEquals(listOf("Hel", "Hello"), replies)
        assertFalse(listener.result.isCompleted)
    }

    @Test
    fun `final carries the saved reply and its id and rev`() {
        listener.onOpen(socket, mockk<Response>())
        listener.onMessage(socket, """{"type":"final","completionText":"Hello","couchDBResponse":{"id":"c1","rev":"1-a"}}""")

        assertEquals(ChatStreamResult.Final("Hello", "c1", "1-a"), listener.result.getCompleted())
        verify { socket.close(ChatStreamListener.NORMAL_CLOSURE, null) }
    }

    @Test
    fun `server error becomes a failure with its message`() {
        listener.onOpen(socket, mockk<Response>())
        listener.onMessage(socket, """{"type":"error","error":"This conversation has reached its 40-turn limit"}""")

        assertEquals(
            ChatStreamResult.Failed("This conversation has reached its 40-turn limit"),
            listener.result.getCompleted()
        )
    }

    @Test
    fun `a handshake that fails before sending leaves the turn free to post`() {
        listener.onFailure(socket, IOException("401"), null)

        assertEquals(ChatStreamResult.Unavailable, listener.result.getCompleted())
    }

    @Test
    fun `a drop after sending fails rather than risk saving the turn twice`() {
        listener.onOpen(socket, mockk<Response>())
        listener.onMessage(socket, """{"type":"partial","response":"Hel"}""")
        listener.onFailure(socket, IOException("connection reset"), null)

        assertEquals(ChatStreamResult.Failed("connection reset"), listener.result.getCompleted())
    }

    @Test
    fun `ignores frames that are not json`() {
        listener.onOpen(socket, mockk<Response>())
        listener.onMessage(socket, "not json")

        assertEquals(emptyList<String>(), replies)
        assertFalse(listener.result.isCompleted)
    }
}

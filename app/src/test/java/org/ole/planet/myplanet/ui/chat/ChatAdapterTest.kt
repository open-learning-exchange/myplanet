package org.ole.planet.myplanet.ui.chat

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.text.Spanned
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import io.noties.markwon.core.spans.StrongEmphasisSpan
import java.lang.reflect.Method
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.model.ChatMessage
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatAdapterTest {

    private lateinit var context: Context
    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: ChatAdapter

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        recyclerView = RecyclerView(context)
        recyclerView.layoutManager = LinearLayoutManager(context)
        adapter = ChatAdapter(context, recyclerView) { _, _, _ -> {} }
    }

    private fun invokeCopyToClipboard(text: String) {
        val method: Method = ChatAdapter::class.java.getDeclaredMethod("copyToClipboard", String::class.java)
        method.isAccessible = true
        method.invoke(adapter, text)
    }

    @Test
    fun `an AI reply is shown as formatted Markdown rather than raw markers`() {
        val holder = adapter.onCreateViewHolder(FrameLayout(context), ChatMessage.RESPONSE) as ChatAdapter.ResponseViewHolder
        holder.bind("A **community survey** helps:\n\n- listen\n- learn", ChatMessage.RESPONSE_SOURCE_NETWORK, shouldAnimate = false) {}

        val shown = holder.itemView.findViewById<TextView>(R.id.text_gchat_message_other).text
        assertFalse(shown.toString().contains("**"))
        assertTrue(shown.toString().contains("community survey"))
        val bold = (shown as Spanned).getSpans(0, shown.length, StrongEmphasisSpan::class.java)
        assertTrue(bold.isNotEmpty())
    }

    @Test
    fun `revealedLength tracks typing progress and ends on the whole rendered reply`() {
        assertEquals(0, ChatAdapter.revealedLength(0, 100, 80))
        assertEquals(40, ChatAdapter.revealedLength(50, 100, 80))
        assertEquals(80, ChatAdapter.revealedLength(100, 100, 80))
        assertEquals(80, ChatAdapter.revealedLength(0, 0, 80))
    }

    @Test
    fun `copyToClipboard writes the text to the clipboard via the cached manager`() {
        val query = "hello world"
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        assertEquals(null, clipboard.primaryClip)

        invokeCopyToClipboard(query)
        invokeCopyToClipboard(query)

        val clip = clipboard.primaryClip
        assertEquals(1, clip?.itemCount ?: 0)
        assertEquals(query, clip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun `copyToClipboard resolves the clipboard service only once across copies`() {
        val countingContext = CountingClipboardContext(context)
        val cachedAdapter = ChatAdapter(countingContext, recyclerView) { _, _, _ -> {} }
        val copyMethod: Method = ChatAdapter::class.java.getDeclaredMethod("copyToClipboard", String::class.java)
        copyMethod.isAccessible = true

        copyMethod.invoke(cachedAdapter, "first")
        copyMethod.invoke(cachedAdapter, "second")
        copyMethod.invoke(cachedAdapter, "third")

        // The ClipboardManager is resolved lazily and cached, so three long-press
        // copies must result in a single getSystemService lookup, not three.
        assertEquals(1, countingContext.clipboardServiceLookups)
        assertTrue(
            "expected the clipboard to hold the last copied text",
            (countingContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .primaryClip?.getItemAt(0)?.text?.toString() == "third"
        )
    }

    private class CountingClipboardContext(base: Context) : ContextWrapper(base) {
        var clipboardServiceLookups = 0
        private var cached: ClipboardManager? = null

        override fun getSystemService(name: String): Any? {
            if (name == Context.CLIPBOARD_SERVICE) {
                clipboardServiceLookups++
                // Return a stable instance so the adapter's lazy cache and the
                // test's verification share the same ClipboardManager.
                if (cached == null) {
                    cached = super.getSystemService(name) as ClipboardManager
                }
                return cached
            }
            return super.getSystemService(name)
        }
    }

    private fun settle(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 2000
        while (!done() && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test
    fun `a streaming reply grows in one bubble and settles without being typed out again`() {
        adapter.addQuery("hi")
        settle { adapter.currentList.size == 1 }

        adapter.showStreamingReply("Hel")
        settle { adapter.currentList.size == 2 }
        adapter.showStreamingReply("Hello")
        settle { adapter.currentList.last().message == "Hello" }
        assertTrue(adapter.finishStreamingReply("Hello there"))
        settle { adapter.currentList.last().message == "Hello there" }

        assertEquals(2, adapter.currentList.size)
        assertEquals(ChatMessage.RESPONSE_SOURCE_STREAM, adapter.currentList.last().source)
        assertFalse(adapter.hasStreamingReply())
        assertFalse(adapter.finishStreamingReply("again"))
    }

    @Test
    fun `dropping a streaming reply removes only its bubble`() {
        adapter.addQuery("hi")
        settle { adapter.currentList.size == 1 }
        adapter.showStreamingReply("Hel")
        settle { adapter.currentList.size == 2 }

        adapter.dropStreamingReply()
        settle { adapter.currentList.size == 1 }

        assertEquals(listOf(ChatMessage.QUERY), adapter.currentList.map { it.viewType })
    }

    @Test
    fun `a streamed reply is shown as Markdown at once`() {
        val holder = adapter.onCreateViewHolder(FrameLayout(context), ChatMessage.RESPONSE) as ChatAdapter.ResponseViewHolder
        holder.bind("A **bold** start", ChatMessage.RESPONSE_SOURCE_STREAM, shouldAnimate = true) {}

        val shown = holder.itemView.findViewById<TextView>(R.id.text_gchat_message_other).text
        assertEquals("A bold start", shown.toString().trim())
    }
}

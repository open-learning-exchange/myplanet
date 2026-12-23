package org.ole.planet.myplanet.ui.voices

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VoiceShareFormatterTest {

    @Test
    fun `plain text drops markdown symbols and keeps link addresses`() {
        assertEquals(
            "Hello bold and italic, see site (https://ole.org)",
            VoiceShareFormatter.messageToPlainText("Hello **bold** and _italic_, see [site](https://ole.org)")
        )
    }

    @Test
    fun `plain text keeps symbols that are not markdown`() {
        assertEquals("2 * 3 * 4 and snake_case_name", VoiceShareFormatter.messageToPlainText("2 * 3 * 4 and snake_case_name"))
    }

    @Test
    fun `plain text shows a link labelled with its own address once`() {
        assertEquals("https://ole.org", VoiceShareFormatter.messageToPlainText("[https://ole.org](https://ole.org)"))
    }

    @Test
    fun `images are left out of both versions`() {
        val message = "Look\n![](resources/abc/photo.jpg)"
        assertEquals("Look", VoiceShareFormatter.messageToPlainText(message))
        assertFalse(VoiceShareFormatter.messageToHtml(message).contains("photo.jpg"))
        assertEquals("", VoiceShareFormatter.messageToPlainText("![](resources/abc/photo.jpg)"))
    }

    @Test
    fun `html keeps bold italics and links and escapes raw html`() {
        val html = VoiceShareFormatter.messageToHtml("**b** *i* [l](https://ole.org) <script>x</script>")
        assertTrue(html.contains("<strong>b</strong>"))
        assertTrue(html.contains("<em>i</em>"))
        assertTrue(html.contains("<a href=\"https://ole.org\">l</a>"))
        assertFalse(html.contains("<script>"))
    }

    @Test
    fun `links that only work inside the app or run scripts become plain labels`() {
        val message = "[file](resources/abc/doc.pdf) [bad](javascript:alert)"
        assertEquals("file bad", VoiceShareFormatter.messageToPlainText(message))
        assertEquals("<p>file bad</p>", VoiceShareFormatter.messageToHtml(message))
    }

    @Test
    fun `parts are ordered title author message link`() {
        assertEquals(
            "Title\n\nAda\n\nHi\n\nView:\nhttps://p.org/voices/1",
            VoiceShareFormatter.plainText("Title", " Ada ", "**Hi**", "View", "https://p.org/voices/1")
        )
        assertEquals(
            "<p>Title</p>\n<p>A &amp; B</p>\n<p><strong>Hi</strong></p>\n<p><a href=\"https://p.org/voices/1\">View</a></p>",
            VoiceShareFormatter.html("Title", "A & B", "**Hi**", "View", "https://p.org/voices/1")
        )
    }

    @Test
    fun `missing author message and link leave no blank sections`() {
        assertEquals("Title", VoiceShareFormatter.plainText("Title", null, null, "View", null))
        assertEquals("<p>Title</p>", VoiceShareFormatter.html("Title", " ", "", "View", null))
    }
}

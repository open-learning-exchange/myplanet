package org.ole.planet.myplanet.ui.voices

import android.text.TextUtils
import androidx.core.net.toUri
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Image
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.node.Text
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.commonmark.renderer.text.TextContentRenderer
import androidx.core.text.htmlEncode

object VoiceShareFormatter {
    private val shareableSchemes = setOf("http", "https", "mailto")
    private val parser = Parser.builder().build()
    private val textRenderer = TextContentRenderer.builder().build()
    private val htmlRenderer = HtmlRenderer.builder().escapeHtml(true).softbreak("<br />\n").build()

    fun plainText(title: String, author: String?, message: String?, linkLabel: String, link: String?): String {
        return listOfNotNull(
            title,
            author?.trim(),
            messageToPlainText(message),
            link?.let { "$linkLabel:\n$it" }
        ).filter { it.isNotBlank() }.joinToString("\n\n")
    }

    fun html(title: String, author: String?, message: String?, linkLabel: String, link: String?): String {
        return listOfNotNull(
            paragraph(title),
            author?.trim()?.takeIf { it.isNotEmpty() }?.let { paragraph(it) },
            messageToHtml(message),
            link?.let { "<p><a href=\"${it.htmlEncode()}\">${linkLabel.htmlEncode()}</a></p>" }
        ).filter { it.isNotBlank() }.joinToString("\n")
    }

    fun messageToPlainText(message: String?): String {
        val document = parseWithoutImages(message)
        document.forEachLink { link ->
            val label = textRenderer.render(link.childrenAsDocument()).trim()
            val destination = link.destination.orEmpty().takeIf { isShareable(it) }
            val text = when {
                destination == null || destination == label || destination == "mailto:$label" -> label
                label.isEmpty() -> destination
                else -> "$label ($destination)"
            }
            link.insertBefore(Text(text))
            link.unlink()
        }
        return textRenderer.render(document).trim()
    }

    fun messageToHtml(message: String?): String {
        val document = parseWithoutImages(message)
        document.forEachLink { link ->
            if (link.firstChild == null) {
                link.unlink()
            } else if (!isShareable(link.destination.orEmpty())) {
                link.moveChildren { link.insertBefore(it) }
                link.unlink()
            }
        }
        return htmlRenderer.render(document).trim()
    }

    private fun paragraph(text: String) = "<p>${text.htmlEncode()}</p>"

    private fun isShareable(destination: String): Boolean =
        destination.toUri().scheme?.lowercase() in shareableSchemes

    private fun parseWithoutImages(message: String?): Node {
        val document = parser.parse(message.orEmpty())
        document.accept(object : AbstractVisitor() {
            override fun visit(image: Image) = image.unlink()
        })
        return document
    }

    private fun Node.forEachLink(action: (Link) -> Unit) {
        val links = mutableListOf<Link>()
        accept(object : AbstractVisitor() {
            override fun visit(link: Link) {
                links.add(link)
            }
        })
        links.forEach(action)
    }

    private fun Link.childrenAsDocument(): Node {
        val document = parser.parse("")
        moveChildren { document.appendChild(it) }
        return document
    }

    private fun Node.moveChildren(move: (Node) -> Unit) {
        var child = firstChild
        while (child != null) {
            val next = child.next
            move(child)
            child = next
        }
    }
}

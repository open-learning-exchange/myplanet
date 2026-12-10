package org.ole.planet.myplanet.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import java.util.UUID
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.callback.OnChatItemClickListener
import org.ole.planet.myplanet.databinding.ItemAiResponseMessageBinding
import org.ole.planet.myplanet.databinding.ItemChatLoadMoreBinding
import org.ole.planet.myplanet.databinding.ItemUserMessageBinding
import org.ole.planet.myplanet.model.ChatMessage
import org.ole.planet.myplanet.utils.DiffUtils
import org.ole.planet.myplanet.utils.MarkdownUtils
import org.ole.planet.myplanet.utils.Utilities

class ChatAdapter(
    val context: Context,
    private val recyclerView: RecyclerView,
    private val onAnimateTyping: (String, (String) -> Unit, () -> Unit) -> (() -> Unit)
) : ListAdapter<ChatMessage, RecyclerView.ViewHolder>(
    DiffUtils.itemCallback(
        { old, new -> old.id == new.id },
        { old, new -> old.message == new.message && old.viewType == new.viewType && old.source == new.source }
    )
) {
    val animatedMessages = HashMap<Int, Boolean>()
    var lastAnimatedPosition: Int = -1
    var onLoadMoreClick: (() -> Unit)? = null

    private var chatItemClickListener: OnChatItemClickListener? = null
    private val clipboardManager by lazy {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }

    fun setOnChatItemClickListener(listener: OnChatItemClickListener) {
        this.chatItemClickListener = listener
    }

    class LoadMoreViewHolder(private val binding: ItemChatLoadMoreBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(onClick: (() -> Unit)?) {
            binding.btnLoadMore.setOnClickListener { onClick?.invoke() }
        }
    }

    class QueryViewHolder(private val textUserMessageBinding: ItemUserMessageBinding, private val copyToClipboard: (String) -> Unit) : RecyclerView.ViewHolder(textUserMessageBinding.root) {
        fun bind(query: String) {
            textUserMessageBinding.textGchatMessageMe.text = query

            textUserMessageBinding.textGchatMessageMe.setOnLongClickListener {
                copyToClipboard(query)
                true
            }
        }
    }

    class ResponseViewHolder(
        private val textAiMessageBinding: ItemAiResponseMessageBinding,
        private val copyToClipboard: (String) -> Unit,
        val context: Context,
        private val recyclerView: RecyclerView,
        private val onAnimateTyping: (String, (String) -> Unit, () -> Unit) -> (() -> Unit)
    ) : RecyclerView.ViewHolder(textAiMessageBinding.root) {
        internal var cancelAnimation: (() -> Unit)? = null

        fun bind(response: String, responseSource: Int, shouldAnimate: Boolean, markAnimated: () -> Unit) {
            textAiMessageBinding.textGchatMessageOther.visibility = View.VISIBLE
            cancelAnimation?.invoke()
            if (responseSource == ChatMessage.RESPONSE_SOURCE_NETWORK) {
                val rendered = MarkdownUtils.parseMarkdown(context, response)
                if (shouldAnimate) {
                    textAiMessageBinding.textGchatMessageOther.text = context.getString(R.string.empty_text)
                    var lastLineCount = -1
                    cancelAnimation = onAnimateTyping(response, { text ->
                        textAiMessageBinding.textGchatMessageOther.text =
                            rendered.subSequence(0, revealedLength(text.length, response.length, rendered.length))
                        textAiMessageBinding.textGchatMessageOther.doOnLayout { view ->
                            val lines = (view as android.widget.TextView).lineCount
                            if (lines != lastLineCount || text.length == response.length) {
                                if (bindingAdapterPosition != RecyclerView.NO_POSITION) {
                                    recyclerView.scrollToPosition(bindingAdapterPosition)
                                }
                                lastLineCount = lines
                            }
                        }
                    }, {
                        MarkdownUtils.setParsedMarkdown(textAiMessageBinding.textGchatMessageOther, rendered)
                        markAnimated()
                    })
                } else {
                    MarkdownUtils.setParsedMarkdown(textAiMessageBinding.textGchatMessageOther, rendered)
                }
            } else if (responseSource == ChatMessage.RESPONSE_SOURCE_STREAM) {
                MarkdownUtils.setParsedMarkdown(
                    textAiMessageBinding.textGchatMessageOther, MarkdownUtils.parseMarkdown(context, response)
                )
            } else if (responseSource == ChatMessage.RESPONSE_SOURCE_SHARED_VIEW_MODEL) {
                if (response.isNotEmpty()) {
                    MarkdownUtils.setMarkdownText(textAiMessageBinding.textGchatMessageOther, response)
                } else {
                    textAiMessageBinding.textGchatMessageOther.visibility = View.GONE
                }
            }
            textAiMessageBinding.textGchatMessageOther.setOnLongClickListener {
                copyToClipboard(response)
                true
            }
        }
    }

    companion object {
        internal fun revealedLength(revealed: Int, rawLength: Int, renderedLength: Int): Int {
            if (rawLength <= 0 || revealed >= rawLength) return renderedLength
            return (revealed.toLong() * renderedLength / rawLength).toInt().coerceIn(0, renderedLength)
        }
    }

    private fun copyToClipboard(text: String) {
        val clip = ClipData.newPlainText("copied Text", text)
        clipboardManager.setPrimaryClip(clip)
        Utilities.toast(
            context,
            context.getString(R.string.copied_to_clipboard),
            Toast.LENGTH_SHORT
        )
    }

    fun addQuery(query: String) {
        val currentList = currentList.toMutableList()
        currentList.add(ChatMessage(query, ChatMessage.QUERY))
        submitList(currentList) {
            scrollToLastItem()
        }
    }

    fun addResponse(response: String, source: Int) {
        val currentList = currentList.toMutableList()
        currentList.add(ChatMessage(response, ChatMessage.RESPONSE, source))
        lastAnimatedPosition = currentList.size - 1
        submitList(currentList) {
            scrollToLastItem()
        }
    }

    private var streamingId: String? = null

    fun showStreamingReply(reply: String) {
        val id = streamingId ?: UUID.randomUUID().toString().also { streamingId = it }
        val message = ChatMessage(reply, ChatMessage.RESPONSE, ChatMessage.RESPONSE_SOURCE_STREAM, id)
        val list = currentList.toMutableList()
        val index = list.indexOfLast { it.id == id }
        if (index >= 0) list[index] = message else list.add(message)
        submitList(list) { scrollToLastItem() }
    }

    fun hasStreamingReply(): Boolean = streamingId != null

    fun finishStreamingReply(reply: String): Boolean {
        if (streamingId == null) return false
        showStreamingReply(reply)
        streamingId = null
        return true
    }

    fun dropStreamingReply() {
        val id = streamingId ?: return
        streamingId = null
        submitList(currentList.filterNot { it.id == id })
    }

    fun clearData() {
        streamingId = null
        animatedMessages.clear()
        lastAnimatedPosition = -1
        submitList(emptyList())
    }

    fun prependMessages(messages: List<ChatMessage>, hasLoadMoreAbove: Boolean) {
        val current = currentList.toMutableList()
        val shift = messages.size + if (hasLoadMoreAbove) 1 else 0
        if (lastAnimatedPosition >= 0) lastAnimatedPosition += shift
        val remapped = HashMap<Int, Boolean>(animatedMessages.size)
        animatedMessages.forEach { (pos, v) -> remapped[pos + shift] = v }
        animatedMessages.clear()
        animatedMessages.putAll(remapped)
        if (current.firstOrNull()?.viewType == ChatMessage.LOAD_MORE) current.removeAt(0)
        val newList = mutableListOf<ChatMessage>()
        if (hasLoadMoreAbove) newList.add(ChatMessage("", ChatMessage.LOAD_MORE))
        newList.addAll(messages)
        newList.addAll(current)
        submitList(newList)
    }

    private fun scrollToLastItem() {
        val lastPosition = itemCount - 1
        if (lastPosition >= 0) {
            recyclerView.scrollToPosition(lastPosition)
        }
    }

    override fun getItemViewType(position: Int): Int {
        return getItem(position).viewType
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            ChatMessage.LOAD_MORE -> {
                val loadMoreBinding = ItemChatLoadMoreBinding.inflate(LayoutInflater.from(context), parent, false)
                LoadMoreViewHolder(loadMoreBinding)
            }
            ChatMessage.QUERY -> {
                val userMessageBinding = ItemUserMessageBinding.inflate(LayoutInflater.from(context), parent, false)
                QueryViewHolder(userMessageBinding, this::copyToClipboard)
            }
            ChatMessage.RESPONSE -> {
                val aiMessageBinding = ItemAiResponseMessageBinding.inflate(LayoutInflater.from(context), parent, false)
                ResponseViewHolder(aiMessageBinding, this::copyToClipboard, context, recyclerView, onAnimateTyping)
            }
            else -> throw IllegalArgumentException("Invalid view type")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val chatItem = getItem(position)
        when (holder.itemViewType) {
            ChatMessage.LOAD_MORE -> (holder as LoadMoreViewHolder).bind(onLoadMoreClick)
            ChatMessage.QUERY -> (holder as QueryViewHolder).bind(chatItem.message)
            ChatMessage.RESPONSE -> {
                val responseViewHolder = holder as ResponseViewHolder
                val shouldAnimate = (position == lastAnimatedPosition && !animatedMessages.containsKey(position))
                responseViewHolder.bind(chatItem.message, chatItem.source, shouldAnimate) {
                    animatedMessages[position] = true
                }
            }
            else -> throw IllegalArgumentException("Invalid view type")
        }
        if (holder.itemViewType != ChatMessage.LOAD_MORE) {
            holder.itemView.setOnClickListener {
                chatItemClickListener?.onChatItemClick(position, chatItem)
            }
        }
    }
    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is ResponseViewHolder) {
            holder.cancelAnimation?.invoke()
        }
    }
}

package org.ole.planet.myplanet.model

import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonSyntaxException
import java.util.UUID
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.GsonUtils
import org.ole.planet.myplanet.utils.toGson

@Entity(tableName = "news", indices = [Index("userId"), Index("replyTo"), Index("_id")])
open class News {
    @PrimaryKey
    @JvmField
    var id: String = ""
    @JvmField
    var _id: String? = null
    var _rev: String? = null
    var userId: String? = null
    var user: String? = null
    var message: String? = null
    var docType: String? = null
    var viewableBy: String? = null
    var viewableId: String? = null
    var avatar: String? = null
    var replyTo: String? = null
    var userName: String? = null
    var messagePlanetCode: String? = null
    var messageType: String? = null
    var updatedDate: Long = 0
    var time: Long = 0
    var createdOn: String? = null
    var parentCode: String? = null
    var imageUrls: List<String>? = null
    var images: String? = null
    var labels: List<String>? = null
    var viewIn: String? = null
    var newsId: String? = null
    var newsRev: String? = null
    var newsUser: String? = null
    var aiProvider: String? = null
    var newsTitle: String? = null
    var conversations: String? = null
    var newsCreatedDate: Long = 0
    var newsUpdatedDate: Long = 0
    var chat: Boolean = false
    var isEdited: Boolean = false
    var reactions: String? = null
    var pendingReactions: String? = null
    var editedTime: Long = 0
    var sharedBy: String? = null
    var isUpdated: Boolean = false

    @Ignore
    var sortDate: Long = 0
    @Ignore
    var parsedViewIn: JsonArray? = null
    @Ignore
    var parsedConversations: List<Conversation>? = null
    @Ignore
    var parsedImageUrls: List<JsonObject>? = null
    @Ignore
    var rawViewIn: String? = null
    @Ignore
    var rawConversations: String? = null
    @Ignore
    var rawImageUrls: List<String>? = null
    @Ignore
    var parsedSharedTeamName: String? = null

    private data class ImagesCache(val raw: String?, val parsed: JsonArray)
    private data class ReactionsCache(
        val raw: String?,
        val parsed: JsonObject,
        val map: Map<String, List<String>>
    )
    private data class PendingReactionsCache(
        val raw: String?,
        val map: Map<String, String>
    )

    @Ignore
    @Volatile
    private var imagesCache: ImagesCache? = null

    @Ignore
    @Volatile
    private var reactionsCache: ReactionsCache? = null

    @Ignore
    @Volatile
    private var pendingReactionsCache: PendingReactionsCache? = null

    @get:Ignore
    val imagesArray: JsonArray
        get() {
            val currentImages = images
            val cache = imagesCache
            if (cache != null && cache.raw == currentImages) {
                return cache.parsed.deepCopy()
            }
            val parsed = if (currentImages == null) {
                JsonArray()
            } else {
                try {
                    GsonUtils.gson.fromJson(currentImages, JsonArray::class.java) ?: JsonArray()
                } catch (_: Exception) {
                    JsonArray()
                }
            }
            imagesCache = ImagesCache(currentImages, parsed)
            return parsed.deepCopy()
        }

    @get:Ignore
    val labelsArray: JsonArray
        get() = buildJsonArray {
            labels?.forEach { s ->
                add(s)
            }
        }.toGson()

    private fun getOrUpdateReactionsCache(): ReactionsCache {
        val currentReactions = reactions
        val cache = reactionsCache
        if (cache != null && cache.raw == currentReactions) {
            return cache
        }
        val parsed = if (currentReactions == null) {
            JsonObject()
        } else {
            try {
                GsonUtils.gson.fromJson(currentReactions, JsonObject::class.java) ?: JsonObject()
            } catch (_: Exception) {
                JsonObject()
            }
        }
        val map = parsed.keySet().mapNotNull { emoji ->
            val users = parsed.get(emoji)
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { if (it.isJsonPrimitive) it.asString else null }
                .orEmpty()
            if (users.isEmpty()) null else emoji to users
        }.toMap()
        val newCache = ReactionsCache(currentReactions, parsed, map)
        reactionsCache = newCache
        return newCache
    }

    @get:Ignore
    val reactionsJson: JsonObject
        get() = getOrUpdateReactionsCache().parsed.deepCopy()

    @get:Ignore
    val reactionsMap: Map<String, List<String>>
        get() = getOrUpdateReactionsCache().map

    @get:Ignore
    val pendingReactionsMap: Map<String, String>
        get() {
            val currentPending = pendingReactions
            val cache = pendingReactionsCache
            if (cache != null && cache.raw == currentPending) {
                return cache.map
            }
            val map = if (currentPending == null) {
                emptyMap()
            } else {
                try {
                    GsonUtils.gson.fromJson(currentPending, JsonObject::class.java)
                        ?.entrySet()
                        ?.filter { it.value.isJsonPrimitive }
                        ?.associate { it.key to it.value.asString }
                        .orEmpty()
                } catch (_: Exception) {
                    emptyMap()
                }
            }
            pendingReactionsCache = PendingReactionsCache(currentPending, map)
            return map
        }

    fun updateReaction(emoji: String, userId: String) {
        val target = if (reactionsMap[emoji]?.contains(userId) == true) "" else emoji
        setReaction(userId, target)
        val pending = JsonObject()
        pendingReactionsMap.forEach { (u, e) -> pending.addProperty(u, e) }
        pending.addProperty(userId, target)
        pendingReactions = GsonUtils.gson.toJson(pending)
    }

    fun applyPendingReactions() {
        pendingReactionsMap.forEach { (userId, emoji) -> setReaction(userId, emoji) }
    }

    private fun setReaction(userId: String, emoji: String) {
        val currentMap = linkedMapOf<String, MutableList<String>>()
        reactionsMap.forEach { (e, users) -> currentMap[e] = users.toMutableList() }

        currentMap.forEach { (e, users) -> if (e != emoji) users.remove(userId) }
        if (emoji.isNotEmpty()) {
            val users = currentMap.getOrPut(emoji) { mutableListOf() }
            if (userId !in users) users.add(userId)
        }

        val obj = JsonObject()
        currentMap.filterValues { it.isNotEmpty() }.forEach { (e, users) ->
            val arr = JsonArray()
            users.forEach { arr.add(it) }
            obj.add(e, arr)
        }
        reactions = GsonUtils.gson.toJson(obj)
    }

    fun updateMessage(newMessage: String) {
        this.message = newMessage
        this.isEdited = true
        this.editedTime = System.currentTimeMillis()
    }

    fun setLabels(images: JsonArray) {
        val newLabels = ArrayList<String>()
        for (ob in images) {
            newLabels.add(ob.asString)
        }
        labels = newLabels
    }

    fun preParse() {
        if (rawViewIn != viewIn || (parsedViewIn == null && !viewIn.isNullOrEmpty())) {
            parsedViewIn = viewIn?.takeIf { it.isNotEmpty() }?.let {
                try { GsonUtils.gson.fromJson(it, JsonArray::class.java) } catch (_: Exception) { null }
            }
            rawViewIn = viewIn
            parsedSharedTeamName = GsonUtils.extractSharedTeamName(this)
        }
        if (rawConversations != conversations || (parsedConversations == null && !conversations.isNullOrEmpty())) {
            parsedConversations = conversations?.takeIf { it.isNotEmpty() }?.let {
                try { GsonUtils.gson.fromJson(it, Array<Conversation>::class.java).toList() } catch (_: Exception) { null }
            }
            rawConversations = conversations
        }
        val currentImageUrls = imageUrls?.toList()
        if (rawImageUrls != currentImageUrls) {
            parsedImageUrls = currentImageUrls?.takeIf { it.isNotEmpty() }?.let { urls ->
                try { urls.map { GsonUtils.gson.fromJson(it, JsonObject::class.java) } } catch (_: Exception) { null }
            }
            rawImageUrls = currentImageUrls
        }
    }

    @get:Ignore
    val isCommunityNews: Boolean
        get() {
            try {
                val array = parsedViewIn ?: if (!viewIn.isNullOrEmpty()) {
                    GsonUtils.gson.fromJson(viewIn, JsonArray::class.java)
                } else null
                if (array != null) {
                    for (e in array) {
                        val `object` = e.asJsonObject
                        if (`object`.has("section") && `object`["section"].asString.equals("community", ignoreCase = true)) {
                            return true
                        }
                    }
                }
            } catch (_: Exception) { }
            return false
        }

    @get:Ignore
    val teamIds: Set<String>
        get() {
            val ids = mutableSetOf<String>()
            if (viewableBy.equals("teams", ignoreCase = true)) viewableId?.let { ids.add(it) }
            try {
                val array = parsedViewIn ?: GsonUtils.gson.fromJson(viewIn.orEmpty(), JsonArray::class.java)
                array?.map { it.asJsonObject }
                    ?.filter { GsonUtils.getString("section", it).equals("teams", ignoreCase = true) }
                    ?.mapTo(ids) { GsonUtils.getString("_id", it) }
            } catch (_: Exception) {
                // malformed viewIn: keep what viewableId gave us
            }
            return ids.filterTo(mutableSetOf()) { it.isNotEmpty() }
        }

    fun calculateSortDate(): Long {
        try {
            if (!viewIn.isNullOrEmpty()) {
                val ar = parsedViewIn ?: GsonUtils.gson.fromJson(viewIn, JsonArray::class.java)
                for (elem in ar) {
                    val obj = elem.asJsonObject
                    if (GsonUtils.getString("section", obj).equals("community", true) && obj.has("sharedDate")) {
                        return GsonUtils.getLong("sharedDate", obj)
                    }
                }
            }
        } catch (_: Exception) {
            // malformed viewIn: keep the default (time)
        }
        return time
    }

    companion object {
        fun createNews(
            map: HashMap<String?, String>,
            user: UserEntity?,
            imageUrls: List<String>?,
            isReply: Boolean = false
        ): News {
            val news = News()
            news.id = "${UUID.randomUUID()}"
            news.message = map["message"]
            news.time = System.currentTimeMillis()
            news.createdOn = user?.planetCode
            news.avatar = ""
            news.docType = "message"
            news.userName = user?.name
            news.parentCode = user?.parentCode
            news.messagePlanetCode = map["messagePlanetCode"]
            news.messageType = map["messageType"]
            news.sharedBy = ""
            if (isReply) {
                news.viewIn = map["viewIn"]
            } else {
                news.viewIn = getViewInJson(map)
            }
            news.chat = map["chat"]?.toBoolean() ?: false

            try {
                news.updatedDate = map["updatedDate"]?.toLong() ?: 0
            } catch (_: Exception) {
                // malformed updatedDate: keep the default (0)
            }

            news.userId = user?.id
            news.replyTo = map["replyTo"] ?: ""
            news.user = GsonUtils.gson.toJson(user?.serializeForEmbedding())
            news.imageUrls = imageUrls?.toList() ?: emptyList()

            map["news"]?.let { newsObj ->
                try {
                    val newsJsonString = newsObj.replace("=", ":")
                    val newsJson = GsonUtils.gson.fromJson(newsJsonString, JsonObject::class.java)
                    news.newsId = GsonUtils.getString("_id", newsJson)
                    news.newsRev = GsonUtils.getString("_rev", newsJson)
                    news.newsUser = GsonUtils.getString("user", newsJson)
                    news.aiProvider = GsonUtils.getString("aiProvider", newsJson)
                    news.newsTitle = GsonUtils.getString("title", newsJson)
                    if (newsJson.has("conversations")) {
                        val conversationsElement = newsJson.get("conversations")
                        if (conversationsElement.isJsonPrimitive && conversationsElement.asJsonPrimitive.isString) {
                            val conversationsString = conversationsElement.asString
                            try {
                                val conversationsArray = GsonUtils.gson.fromJson(conversationsString, JsonArray::class.java)
                                if (!conversationsArray.isEmpty) {
                                    val conversationsList = ArrayList<HashMap<String, String>>()
                                    conversationsArray.forEach { conversationElement ->
                                        val conversationObj = conversationElement.asJsonObject
                                        val conversationMap = HashMap<String, String>()
                                        conversationMap["query"] = GsonUtils.getString("query", conversationObj)
                                        conversationMap["response"] = GsonUtils.getString("response", conversationObj)
                                        conversationsList.add(conversationMap)
                                    }
                                    news.conversations = GsonUtils.gson.toJson(conversationsList)
                                }
                            } catch (_: JsonSyntaxException) {
                                // malformed conversations: keep the default (unset)
                            }
                        }
                    }
                    news.newsCreatedDate = GsonUtils.getLong("createdDate", newsJson)
                    news.newsUpdatedDate = GsonUtils.getLong("updatedDate", newsJson)
                } catch (_: JsonSyntaxException) {
                    // malformed news json: keep the defaults (unset)
                }
            }

            return news
        }

        fun getViewInJson(map: HashMap<String?, String>): String {
            val viewInArray = buildJsonArray {
                if (!map["viewInId"].isNullOrEmpty()) {
                    add(buildJsonObject {
                        put("_id", map["viewInId"])
                        put("section", map["viewInSection"])
                        put("name", map["name"])
                    })
                }
            }
            return viewInArray.toString()
        }

        fun createImageListEntry(path: String, resourceId: String = UUID.randomUUID().toString()): String {
            val jsonObject = JsonObject()
            jsonObject.addProperty("imageUrl", path)
            jsonObject.addProperty("fileName", FileUtils.getFileNameFromUrl(path))
            jsonObject.addProperty("resourceId", resourceId)
            return GsonUtils.gson.toJson(jsonObject)
        }

        fun containsImagePath(imageList: List<String>, path: String): Boolean {
            return imageList.any { imageJson ->
                try {
                    val imgObject = GsonUtils.gson.fromJson(imageJson, JsonObject::class.java)
                    GsonUtils.getString("imageUrl", imgObject) == path
                } catch (_: Exception) {
                    false
                }
            }
        }
    }
}

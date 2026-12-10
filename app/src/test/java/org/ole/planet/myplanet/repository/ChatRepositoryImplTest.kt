package org.ole.planet.myplanet.repository

import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.data.api.ChatApiService
import org.ole.planet.myplanet.data.api.ChatStreamResult
import org.ole.planet.myplanet.data.room.dao.ChatDao
import org.ole.planet.myplanet.model.AiProvider
import org.ole.planet.myplanet.model.ChatHistory
import org.ole.planet.myplanet.model.ChatResponse
import org.ole.planet.myplanet.model.CouchDBResponse
import org.ole.planet.myplanet.model.NewsShare
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.services.sync.ServerUrlMapper
import org.ole.planet.myplanet.utils.ServerReachabilityProvider
import org.ole.planet.myplanet.utils.TestDispatcherProvider

@OptIn(ExperimentalCoroutinesApi::class)
class ChatRepositoryImplTest {
    private lateinit var chatRepository: ChatRepositoryImpl
    private val chatDao: ChatDao = mockk(relaxed = true)
    private val chatApiService: ChatApiService = mockk(relaxed = true)
    private val serverUrlMapper: ServerUrlMapper = mockk(relaxed = true)
    private val sharedPrefManager: SharedPrefManager = mockk(relaxed = true)
    private val serverReachabilityProvider: ServerReachabilityProvider = mockk(relaxed = true)
    private val testDispatcher = kotlinx.coroutines.test.StandardTestDispatcher()
    private val dispatcherProvider = TestDispatcherProvider(testDispatcher)

    @Before
    fun setup() {
        every { sharedPrefManager.rawPreferences } returns mockk(relaxed = true)
        every { sharedPrefManager.getRawString(any(), any()) } returns ""
        coEvery { chatApiService.streamChat(any(), any()) } returns ChatStreamResult.Unavailable
        chatRepository = ChatRepositoryImpl(chatDao, chatApiService, serverUrlMapper, sharedPrefManager,
            serverReachabilityProvider, Gson())
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun fetchAiProviders_returnsMap() = runTest {
        val serverUrl = "http://example.com"
        val mockMapping = ServerUrlMapper.UrlMapping(primaryUrl = serverUrl)
        val mockResponse = mapOf("provider1" to true, "provider2" to false)
        val mockPrefs = mockk<SharedPreferences>(relaxed = true)

        every { sharedPrefManager.rawPreferences } returns mockPrefs
        every { serverUrlMapper.processUrl(serverUrl) } returns mockMapping
        coEvery { serverUrlMapper.updateServerIfNecessary(any(), any(), any()) } answers { }
        coEvery { chatApiService.fetchAiProviders() } returns mockResponse

        chatRepository.reachabilityCheck = { true }
        val result = chatRepository.fetchAiProviders(serverUrl)

        assertEquals(mockResponse, result)
        verify(exactly = 1) { serverUrlMapper.processUrl(serverUrl) }
        coVerify(exactly = 1) { serverUrlMapper.updateServerIfNecessary(mockMapping, mockPrefs, any()) }
        coVerify(exactly = 1) { chatApiService.fetchAiProviders() }
    }

    @Test
    fun getChatHistoryForUser_returnsEmptyListForNullOrEmptyUserName() = runTest {
        val resultNull = chatRepository.getChatHistoryForUser(null)
        assertTrue(resultNull.isEmpty())

        val resultEmpty = chatRepository.getChatHistoryForUser("")
        assertTrue(resultEmpty.isEmpty())
    }

    @Test
    fun getChatHistoryForUser_delegatesToDaoAndSortsByRepositoryOrdering() = runTest {
        val userName = "testUser"
        val oldestChat = ChatHistory().apply {
            user = userName
            createdDate = "1000"
            updatedDate = "1000"
        }
        val middleChat = ChatHistory().apply {
            user = userName
            createdDate = "2000"
            updatedDate = "1500"
        }
        val newestChat = ChatHistory().apply {
            user = userName
            createdDate = "1000"
            updatedDate = "3000"
        }

        val reversedDaoList = listOf(oldestChat, middleChat, newestChat)
        coEvery { chatDao.getByUser(userName) } returns reversedDaoList

        val result = chatRepository.getChatHistoryForUser(userName)

        assertEquals(listOf(newestChat, middleChat, oldestChat), result)
        coVerify(exactly = 1) { chatDao.getByUser(userName) }
    }

    @Test
    fun getChatHistoryForUser_keepsDaoOrderForTiesNullAndUnparseableDates() = runTest {
        val userName = "testUser"
        val nullDates = ChatHistory().apply {
            user = userName
            createdDate = null
            updatedDate = null
        }
        val unparseableDates = ChatHistory().apply {
            user = userName
            createdDate = "not-a-date"
            updatedDate = "also-not-a-date"
        }
        val newestTieFirst = ChatHistory().apply {
            user = userName
            createdDate = "5000"
            updatedDate = null
        }
        val middle = ChatHistory().apply {
            user = userName
            createdDate = "1000"
            updatedDate = "1000"
        }
        val newestTieSecond = ChatHistory().apply {
            user = userName
            createdDate = null
            updatedDate = "5000"
        }

        val daoOrder = listOf(nullDates, newestTieFirst, unparseableDates, middle, newestTieSecond)
        coEvery { chatDao.getByUser(userName) } returns daoOrder

        val result = chatRepository.getChatHistoryForUser(userName)

        assertEquals(listOf(newestTieFirst, newestTieSecond, middle, nullDates, unparseableDates), result)
        coVerify(exactly = 1) { chatDao.getByUser(userName) }
    }


    @Test
    fun getLatestRev_findsHighestRevByNumericPrefix() = runTest {
        val id = "123"
        coEvery { chatDao.getRevsByDocId(id) } returns listOf("1-abc", "10-def", "2-ghi")

        val result = chatRepository.getLatestRev(id)

        assertEquals("10-def", result)
    }

    @Test
    fun insertChatHistoryList_upsertsAllViaDao() = runTest {
        val chatObj1 = JsonObject().apply {
            addProperty("_id", "1")
            addProperty("_rev", "1-rev")
            add("conversations", JsonArray())
        }
        val chatObj2 = JsonObject().apply {
            addProperty("_id", "2")
            addProperty("_rev", "2-rev")
            add("conversations", JsonArray())
        }
        val slot = slot<List<ChatHistory>>()
        coEvery { chatDao.upsertAll(capture(slot)) } returns Unit

        chatRepository.insertChatHistoryList(listOf(chatObj1, chatObj2))

        coVerify(exactly = 1) { chatDao.upsertAll(any()) }
        assertEquals(2, slot.captured.size)
    }

    @Test
    fun insertChatHistoryFromSync_unwrapsDocAndUpsertsBatch() = runTest {
        val chatDoc = JsonObject().apply {
            addProperty("_id", "chat123")
            addProperty("_rev", "1-rev")
            addProperty("title", "Test Chat")
            add("conversations", JsonArray())
        }
        val wrapper = JsonObject().apply { add("doc", chatDoc) }
        val slot = slot<List<ChatHistory>>()
        coEvery { chatDao.upsertAll(capture(slot)) } returns Unit

        chatRepository.insertChatHistoryFromSync(listOf(wrapper))

        coVerify(exactly = 1) { chatDao.upsertAll(any()) }
        val inserted = slot.captured.first()
        assertEquals("chat123", inserted._id)
        assertEquals("Test Chat", inserted.title)
    }

    @Test
    fun sendNewChatRequest_callsChatApiService() = runTest {
        val query = "test query"
        val user = "testUser"
        val aiProvider = AiProvider("OpenAI", "GPT-4")
        val couchDb = CouchDBResponse(ok = true, id = "test-id", rev = "test-rev")
        val mockResponse = retrofit2.Response.success(ChatResponse(status = "Success", chat = "test chat", couchDBResponse = couchDb))

        coEvery { chatApiService.sendChatRequest(any()) } returns mockResponse

        val result = chatRepository.sendNewChatRequest(query, user, aiProvider)

        assertEquals(ChatResult.Success("test chat", "test-id", "test-rev"), result)
        coVerify(exactly = 1) { chatApiService.sendChatRequest(any<okhttp3.RequestBody>()) }
    }

    @Test
    fun sendNewChatRequest_sendsCourseContextSeparatelyFromTheTitledContent() = runTest {
        val body = slot<okhttp3.RequestBody>()
        val couchDb = CouchDBResponse(ok = true, id = "chat-1", rev = "1-a")
        coEvery { chatApiService.sendChatRequest(capture(body)) } returns
            retrofit2.Response.success(ChatResponse(status = "Success", chat = "answer", couchDBResponse = couchDb))
        val saved = slot<List<ChatHistory>>()
        coEvery { chatDao.upsertAll(capture(saved)) } returns Unit

        chatRepository.sendNewChatRequest("What is this step about?", "asake", AiProvider("openai", "gpt"), "Course \"Intro\", Step 2")

        val buffer = okio.Buffer().also { body.captured.writeTo(it) }
        val data = Gson().fromJson(buffer.readUtf8(), JsonObject::class.java).getAsJsonObject("data")
        assertEquals("What is this step about?", data.get("content").asString)
        assertEquals("Course \"Intro\", Step 2", data.getAsJsonObject("context").get("data").asString)
        assertEquals("What is this step about?", saved.captured.first().title)
    }

    @Test
    fun sendNewChatRequest_withoutContext_omitsTheContextField() = runTest {
        val body = slot<okhttp3.RequestBody>()
        val couchDb = CouchDBResponse(ok = true, id = "chat-1", rev = "1-a")
        coEvery { chatApiService.sendChatRequest(capture(body)) } returns
            retrofit2.Response.success(ChatResponse(status = "Success", chat = "answer", couchDBResponse = couchDb))

        chatRepository.sendNewChatRequest("hello", "asake", AiProvider("openai", "gpt"))

        val buffer = okio.Buffer().also { body.captured.writeTo(it) }
        val data = Gson().fromJson(buffer.readUtf8(), JsonObject::class.java).getAsJsonObject("data")
        assertTrue(!data.has("context"))
    }

    @Test
    fun sendContinueChatRequest_callsChatApiService() = runTest {
        val message = "test message"
        val user = "testUser"
        val aiProvider = AiProvider("OpenAI", "GPT-4")
        val id = "chat-123"
        val rev = "1-rev"
        val couchDb = CouchDBResponse(ok = true, id = id, rev = "2-rev")
        val mockResponse = retrofit2.Response.success(ChatResponse(status = "Success", chat = "test chat", couchDBResponse = couchDb))

        coEvery { chatApiService.sendChatRequest(any()) } returns mockResponse

        val result = chatRepository.sendContinueChatRequest(message, user, aiProvider, id, rev)

        assertEquals(ChatResult.Success("test chat", id, "2-rev"), result)
        coVerify(exactly = 1) { chatApiService.sendChatRequest(any<okhttp3.RequestBody>()) }
    }

    @Test
    fun sendContinueChatRequest_failedResponse_doesNotSaveATurnWithABlankReply() = runTest {
        val mockResponse = retrofit2.Response.success(ChatResponse(status = "Error", chat = null, couchDBResponse = null))
        coEvery { chatApiService.sendChatRequest(any()) } returns mockResponse

        val result = chatRepository.sendContinueChatRequest("hello", "testUser", AiProvider("OpenAI", "GPT-4"), "chat-123", "1-rev")

        assertTrue(result is ChatResult.Error)
        coVerify(exactly = 0) { chatDao.findByDocId(any()) }
        coVerify(exactly = 0) { chatDao.update(any()) }
    }

    @Test
    fun sendNewChatRequest_serverErrorStatus_surfacesTheErrorBodyMessage() = runTest {
        val errorJson = """{"error":"Internal Server Error","message":"Invalid API key"}"""
        val mockResponse = retrofit2.Response.error<ChatResponse>(
            500,
            errorJson.toResponseBody("application/json".toMediaType())
        )
        coEvery { chatApiService.sendChatRequest(any()) } returns mockResponse

        val result = chatRepository.sendNewChatRequest("hello", "testUser", AiProvider("OpenAI", "GPT-4"))

        assertEquals(ChatResult.Error("Invalid API key"), result)
    }

    @Test
    fun sendContinueChatRequest_serverErrorWithoutMessage_fallsBackToErrorField() = runTest {
        val mockResponse = retrofit2.Response.error<ChatResponse>(
            404,
            """{"error":"Not Found"}""".toResponseBody("application/json".toMediaType())
        )
        coEvery { chatApiService.sendChatRequest(any()) } returns mockResponse

        val result = chatRepository.sendContinueChatRequest("hello", "testUser", AiProvider("OpenAI", "GPT-4"), "chat-123", "1-rev")

        assertEquals(ChatResult.Error("Not Found"), result)
    }

    @Test
    fun sendNewChatRequest_serverErrorWithUnreadableBody_isNeverBlank() = runTest {
        val mockResponse = retrofit2.Response.error<ChatResponse>(
            502,
            "<html>bad gateway</html>".toResponseBody("text/html".toMediaType())
        )
        coEvery { chatApiService.sendChatRequest(any()) } returns mockResponse

        val result = chatRepository.sendNewChatRequest("hello", "testUser", AiProvider("OpenAI", "GPT-4"))

        assertTrue(result is ChatResult.Error && result.message.isNotBlank())
    }

    @Test
    fun sendContinueChatRequest_networkError_doesNotSaveATurnWithABlankReply() = runTest {
        coEvery { chatApiService.sendChatRequest(any()) } throws java.io.IOException("offline")

        val result = chatRepository.sendContinueChatRequest("hello", "testUser", AiProvider("OpenAI", "GPT-4"), "chat-123", "1-rev")

        assertTrue(result is ChatResult.Error)
        coVerify(exactly = 0) { chatDao.update(any()) }
    }

    @Test
    fun `extractSharedViewInIds returns empty map for empty list`() {
        val result = chatRepository.extractSharedViewInIds(emptyList())
        assertTrue(result.isEmpty())
    }

    @Test
    fun `extractSharedViewInIds ignores news with null newsId`() {
        val news = NewsShare(null, """[{"_id":"id1"}]""")
        val result = chatRepository.extractSharedViewInIds(listOf(news))
        assertTrue(result.isEmpty())
    }

    @Test
    fun `extractSharedViewInIds extracts unique viewIn ids grouped by newsId`() {
        val news1 = NewsShare("news_1", """[{"_id":"id1"}, {"_id":"id2"}]""")
        val news2 = NewsShare("news_1", """[{"_id":"id2"}, {"_id":"id3"}]""")
        val news3 = NewsShare("news_2", """[{"_id":"id4"}]""")

        val result = chatRepository.extractSharedViewInIds(listOf(news1, news2, news3))

        assertEquals(2, result.size)
        assertEquals(setOf("id1", "id2", "id3"), result["news_1"])
        assertEquals(setOf("id4"), result["news_2"])
    }

    @Test
    fun `extractSharedViewInIds handles malformed json gracefully`() {
        val news1 = NewsShare("news_1", "malformed json")
        val news2 = NewsShare("news_2", """{"not":"an array"}""")
        val news3 = NewsShare("news_3", null)
        val news4 = NewsShare("news_4", """[{"no_id":"present"}]""")

        val result = chatRepository.extractSharedViewInIds(listOf(news1, news2, news3, news4))

        assertEquals(4, result.size)
        assertTrue(result["news_1"]!!.isEmpty())
        assertTrue(result["news_2"]!!.isEmpty())
        assertTrue(result["news_3"]!!.isEmpty())
        assertTrue(result["news_4"]!!.isEmpty())
    }

    @Test
    fun getLatestRev_spansDigitBoundary() = runTest {
        val id = "digit_boundary_id"
        coEvery { chatDao.getRevsByDocId(id) } returns listOf("9-abc", "10-def")

        val result = chatRepository.getLatestRev(id)

        assertEquals("10-def", result)
    }

    @Test
    fun getLatestRev_handlesNullRevAmongValidRevs() = runTest {
        val id = "null_rev_id"
        coEvery { chatDao.getRevsByDocId(id) } returns listOf("1-abc", null, "2-def")

        val result = chatRepository.getLatestRev(id)

        assertEquals("2-def", result)
    }

    @Test
    fun getLatestRev_handlesRevWithNoLeadingInteger() = runTest {
        val id = "no_leading_int_id"
        coEvery { chatDao.getRevsByDocId(id) } returns listOf("invalid_rev", "5-abc", "no-leading-int")

        val result = chatRepository.getLatestRev(id)

        assertEquals("5-abc", result)
    }

    @Test
    fun getLatestRev_returnsNullWhenNoRowsExist() = runTest {
        val id = "empty_id"
        coEvery { chatDao.getRevsByDocId(id) } returns emptyList()

        val result = chatRepository.getLatestRev(id)

        assertNull(result)
    }

    @Test
    fun sendNewChatRequest_whenStreamed_passesTheReplySoFarAndSavesTheFinalReply() = runTest {
        val sentData = slot<String>()
        coEvery { chatApiService.streamChat(capture(sentData), any()) } coAnswers {
            secondArg<(String) -> Unit>().invoke("Hel")
            secondArg<(String) -> Unit>().invoke("Hello")
            ChatStreamResult.Final("Hello", "chat-1", "1-a")
        }
        val saved = slot<List<ChatHistory>>()
        coEvery { chatDao.upsertAll(capture(saved)) } returns Unit
        val replies = mutableListOf<String>()

        val result = chatRepository.sendNewChatRequest("hi", "asake", AiProvider("openai", "gpt")) { replies += it }

        assertEquals(ChatResult.Success("Hello", "chat-1", "1-a"), result)
        assertEquals(listOf("Hel", "Hello"), replies)
        assertEquals("hi", Gson().fromJson(sentData.captured, JsonObject::class.java).get("content").asString)
        assertEquals("Hello", saved.captured.first().conversations?.first()?.response)
        coVerify(exactly = 0) { chatApiService.sendChatRequest(any()) }
    }

    @Test
    fun sendContinueChatRequest_whenStreamFails_reportsItWithoutPostingTheTurnAgain() = runTest {
        coEvery { chatApiService.streamChat(any(), any()) } returns ChatStreamResult.Failed("The AI provider could not answer")

        val result = chatRepository.sendContinueChatRequest("hi", "asake", AiProvider("openai", "gpt"), "chat-1", "1-a")

        assertEquals(ChatResult.Error("The AI provider could not answer"), result)
        coVerify(exactly = 0) { chatApiService.sendChatRequest(any()) }
    }

    @Test
    fun fetchAiProviders_savesAListWithAConfiguredProvider() = runTest {
        coEvery { chatApiService.fetchAiProviders() } returns mapOf("openai" to true, "gemini" to false)

        chatRepository.fetchAiProviders("http://example.com")

        verify { sharedPrefManager.setRawString("ai_providers", """{"openai":true,"gemini":false}""") }
    }

    @Test
    fun fetchAiProviders_keepsTheSavedListWhenNoProviderIsConfigured() = runTest {
        coEvery { chatApiService.fetchAiProviders() } returns mapOf("openai" to false)

        chatRepository.fetchAiProviders("http://example.com")

        verify(exactly = 0) { sharedPrefManager.setRawString("ai_providers", any()) }
    }

    @Test
    fun getCachedAiProviders_returnsTheSavedList() {
        every { sharedPrefManager.getRawString("ai_providers", any()) } returns """{"openai":true,"gemini":false}"""

        assertEquals(mapOf("openai" to true, "gemini" to false), chatRepository.getCachedAiProviders())
    }

    @Test
    fun getCachedAiProviders_withoutASavedList_usesTheConfiguredModels() {
        every { sharedPrefManager.getRawString("ai_models", any()) } returns """{"openai":"gpt-4o","deepseek":"deepseek-chat"}"""

        assertEquals(mapOf("openai" to true, "deepseek" to true), chatRepository.getCachedAiProviders())
    }

    @Test
    fun getCachedAiProviders_withNothingSaved_returnsNull() {
        assertNull(chatRepository.getCachedAiProviders())
    }
}

package org.ole.planet.myplanet.ui.chat

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.ole.planet.myplanet.model.AiProvider
import org.ole.planet.myplanet.model.ChatHistory
import org.ole.planet.myplanet.model.Conversation
import org.ole.planet.myplanet.model.News
import org.ole.planet.myplanet.model.NewsShare
import org.ole.planet.myplanet.model.TableDataUpdate
import org.ole.planet.myplanet.model.TeamSummary
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.ChatRepository
import org.ole.planet.myplanet.repository.ChatResult
import org.ole.planet.myplanet.repository.CommunityConfiguration
import org.ole.planet.myplanet.repository.ConfigurationsRepository
import org.ole.planet.myplanet.repository.TeamsRepository
import org.ole.planet.myplanet.repository.UserRepository
import org.ole.planet.myplanet.repository.VoicesRepository
import org.ole.planet.myplanet.services.sync.RealtimeSyncManager
import org.ole.planet.myplanet.utils.MainDispatcherRule
import org.ole.planet.myplanet.utils.TestDispatcherProvider

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {

    private lateinit var viewModel: ChatViewModel
    private lateinit var chatRepository: ChatRepository
    private lateinit var userRepository: UserRepository
    private lateinit var teamsRepository: TeamsRepository
    private lateinit var voicesRepository: VoicesRepository
    private lateinit var configurationsRepository: ConfigurationsRepository
    private val testDispatcher = StandardTestDispatcher()
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)
    private lateinit var dispatcherProvider: TestDispatcherProvider
    private lateinit var realtimeSyncManager: RealtimeSyncManager
    private val dataUpdateFlow = MutableSharedFlow<TableDataUpdate>()

    @Before
    fun setup() {
        chatRepository = mockk(relaxed = true)
        userRepository = mockk(relaxed = true)
        teamsRepository = mockk(relaxed = true)
        voicesRepository = mockk(relaxed = true)
        configurationsRepository = mockk(relaxed = true)
        dispatcherProvider = TestDispatcherProvider(testDispatcher)
        realtimeSyncManager = mockk(relaxed = true)
        io.mockk.every { realtimeSyncManager.updatesFor("chats") } returns dataUpdateFlow
        io.mockk.every { chatRepository.getCachedAiProviders() } returns null
        viewModel = ChatViewModel(chatRepository, userRepository, teamsRepository, voicesRepository, dispatcherProvider, realtimeSyncManager, configurationsRepository)
    }

    @Test
    fun `restoreChat loads the user's saved conversation into the selection`() = runTest(testDispatcher) {
        val turn = Conversation().apply { query = "What is Planet?"; response = "A learning platform" }
        coEvery { chatRepository.getChatHistoryForUser("shika") } returns listOf(
            ChatHistory().apply { _id = "chat1"; _rev = "2-abc"; aiProvider = "openai"; conversations = listOf(turn) }
        )

        assertTrue(viewModel.restoreChat("chat1", "shika"))

        assertEquals(listOf(turn), viewModel.selectedChatHistory.value)
        assertEquals("chat1", viewModel.selectedId.value)
        assertEquals("2-abc", viewModel.selectedRev.value)
        assertEquals("openai", viewModel.selectedAiProvider.value)
    }

    @Test
    fun `restoreChat can hide the course context sent with the first question`() = runTest(testDispatcher) {
        val first = Conversation().apply {
            query = "[Context: Course \"Challenge course\", Step 3: \"Report\". Content: Write ![](img.png)]\n\nWhat should my report include?"
            response = "Describe what you learned"
        }
        val second = Conversation().apply { query = "Thanks"; response = "You're welcome" }
        coEvery { chatRepository.getChatHistoryForUser("shika") } returns listOf(
            ChatHistory().apply { _id = "chat1"; conversations = listOf(first, second) }
        )

        viewModel.restoreChat("chat1", "shika", hideCourseContext = true)

        assertEquals(
            listOf("What should my report include?", "Thanks"),
            viewModel.selectedChatHistory.value?.map { it.query }
        )
        assertEquals("Describe what you learned", viewModel.selectedChatHistory.value?.first()?.response)
    }

    @Test
    fun `stripCourseContext leaves ordinary questions untouched`() {
        assertEquals("What is [this]?", ChatViewModel.stripCourseContext("What is [this]?"))
        assertEquals("[Context: unterminated", ChatViewModel.stripCourseContext("[Context: unterminated"))
        assertNull(ChatViewModel.stripCourseContext(null))
    }

    @Test
    fun `restoreChat leaves the selection empty when the conversation is not the user's`() = runTest(testDispatcher) {
        coEvery { chatRepository.getChatHistoryForUser("shika") } returns emptyList()

        assertFalse(viewModel.restoreChat("chat1", "shika"))

        assertNull(viewModel.selectedChatHistory.value)
        assertEquals("", viewModel.selectedId.value)
    }

    @Test
    fun `shouldFetchAiProviders returns true when aiProviders is null and aiProvidersLoading is false`() {
        assertTrue(viewModel.shouldFetchAiProviders())
    }

    @Test
    fun `shouldFetchAiProviders returns false when aiProvidersLoading is set to true`() {
        viewModel.setAiProvidersLoading(true)
        assertFalse(viewModel.shouldFetchAiProviders())
    }

    @Test
    fun `shouldFetchAiProviders returns false after setAiProviders`() {
        viewModel.setAiProviders(mapOf("openai" to true))
        assertFalse(viewModel.shouldFetchAiProviders())
    }

    @Test
    fun `refreshChatSignal seeds an initial load value for a cold ViewModel`() = runTest {
        val signals = mutableListOf<Unit>()
        val job = launch(testDispatcher) {
            viewModel.refreshChatSignal.collect { signals.add(it) }
        }
        testScheduler.advanceUntilIdle()

        assertEquals(1, signals.size)
        job.cancel()
    }

    @Test
    fun `refreshChatSignal emits when RealtimeSyncManager emits chats update`() = runTest {
        val signals = mutableListOf<Unit>()
        val job = launch(testDispatcher) {
            viewModel.refreshChatSignal.collect { signals.add(it) }
        }
        testScheduler.advanceUntilIdle()
        signals.clear()

        dataUpdateFlow.emit(TableDataUpdate("chats", 0, 1))
        testScheduler.advanceUntilIdle()

        assertEquals(1, signals.size)
        job.cancel()
    }

    @Test
    fun `chats update reloads the chat history list`() = runTest {
        val user = UserEntity(_id = "user123", planetCode = "planet1", name = "Test User")
        val firstChat = ChatHistory().apply {
            _id = "chat1"
            createdDate = "1"
            updatedDate = "1"
        }
        val secondChat = ChatHistory().apply {
            _id = "chat2"
            createdDate = "2"
            updatedDate = "2"
        }
        coEvery { userRepository.getUserModel() } returns user
        coEvery { chatRepository.getChatHistoryForUser("Test User") } returnsMany listOf(
            listOf(firstChat),
            listOf(firstChat, secondChat)
        )

        // Same wiring as ChatHistoryFragment.setupRealtimeSync: every signal reloads the list
        val job = launch(testDispatcher) {
            viewModel.refreshChatSignal.collect { viewModel.loadChatHistoryScreenData() }
        }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(firstChat), viewModel.screenData.value?.chatHistory)

        dataUpdateFlow.emit(TableDataUpdate("chats", 1, 0))
        testScheduler.advanceUntilIdle()

        coVerify(exactly = 2) { chatRepository.getChatHistoryForUser("Test User") }
        assertEquals(listOf(firstChat, secondChat), viewModel.screenData.value?.chatHistory)
        job.cancel()
    }

    @Test
    fun `refreshChatSignal delivers a missed update to a subscriber that attaches after the emit`() = runTest {
        testScheduler.advanceUntilIdle()

        dataUpdateFlow.emit(TableDataUpdate("chats", 1, 0, true))
        testScheduler.advanceUntilIdle()

        val signals = mutableListOf<Unit>()
        val job = launch(testDispatcher) {
            viewModel.refreshChatSignal.collect { signals.add(it) }
        }
        testScheduler.advanceUntilIdle()

        assertEquals(1, signals.size)
        job.cancel()
    }

    @Test
    fun `clearChatState resets selectedChatHistory, selectedId, selectedRev, and selectedAiProvider to their initial values`() {
        val dummyHistory = listOf(Conversation())
        viewModel.setSelectedChatHistory(dummyHistory)
        viewModel.setSelectedId("test_id")
        viewModel.setSelectedRev("test_rev")
        viewModel.setSelectedAiProvider("openai")

        assertEquals(dummyHistory, viewModel.selectedChatHistory.value)
        assertEquals("test_id", viewModel.selectedId.value)
        assertEquals("test_rev", viewModel.selectedRev.value)
        assertEquals("openai", viewModel.selectedAiProvider.value)

        viewModel.clearChatState()

        assertNull(viewModel.selectedChatHistory.value)
        assertEquals("", viewModel.selectedId.value)
        assertEquals("", viewModel.selectedRev.value)
        assertNull(viewModel.selectedAiProvider.value)
    }

    @Test
    fun `parseAndBuildInitialPage sets pagination state and returns messages`() = runTest {
        val json = "[{\"query\":\"q1\",\"response\":\"r1\"}]"
        val messages = viewModel.parseAndBuildInitialPage(json)
        assertEquals(1, viewModel.allConversations.size)
        assertEquals(1, viewModel.loadedCount)
        assertEquals(2, messages.size) // query and response
    }

    @Test
    fun `processChatHistory sets pagination state and returns messages`() {
        val conversations = listOf(Conversation().apply { query = "q1"; response = "r1" })
        val messages = viewModel.processChatHistory(conversations)
        assertEquals(1, viewModel.allConversations.size)
        assertEquals(1, viewModel.loadedCount)
        assertEquals(2, messages.size)
    }

    @Test
    fun `loadMoreConversations returns older messages and updates loadedCount`() {
        val conversations = List(25) { Conversation().apply { query = "q$it"; response = "r$it" } }
        viewModel.processChatHistory(conversations)
        assertEquals(20, viewModel.loadedCount)
        val (messages, hasMore) = viewModel.loadMoreConversations()
        assertEquals(25, viewModel.loadedCount)
        assertEquals(false, hasMore)
        assertEquals(10, messages.size) // 5 conversations * 2 messages each = 10 messages
    }

    @Test
    fun `clearPaginationState resets allConversations and loadedCount`() {
        viewModel.processChatHistory(listOf(Conversation()))
        viewModel.clearPaginationState()
        assertTrue(viewModel.allConversations.isEmpty())
        assertEquals(0, viewModel.loadedCount)
    }

    @Test
    fun `loadChatHistoryScreenData fetches all data correctly when no caches are provided`() = runTest {
        val user = UserEntity(_id = "user123", planetCode = "planet1", name = "Test User")
        val conversation = ChatHistory().apply {
            createdDate = "123"
            updatedDate = "123"
        }
        val news = NewsShare("news_1", """[{"_id":"planet1"}]""")
        every { chatRepository.extractSharedViewInIds(listOf(news)) } returns mapOf("news_1" to setOf("planet1"))
        val team = mockk<TeamSummary>(relaxed = true)

        coEvery { userRepository.getUserModel() } returns user
        coEvery { voicesRepository.getPlanetMessageShares("planet1") } returns listOf(news)
        coEvery { chatRepository.getChatHistoryForUser("Test User") } returns listOf(conversation)
        coEvery { teamsRepository.getTeamSummaries("user123") } returns listOf(team)
        coEvery { teamsRepository.getShareableEnterpriseSummaries("user123") } returns listOf(team)
        coEvery { teamsRepository.getTeamSummaryById("community1@parent1") } returns team
        every { configurationsRepository.getCommunityConfiguration() } returns CommunityConfiguration("parent1", "community1", null)

        val job = launch(testDispatcher) {
            viewModel.screenData.collect {}
        }

        viewModel.loadChatHistoryScreenData()

        testScheduler.advanceUntilIdle()

        val result = viewModel.screenData.value
        org.junit.Assert.assertNotNull(result)
        result!!

        assertEquals(user, result.currentUser)
        assertEquals(listOf(conversation), result.chatHistory)
        assertEquals(mapOf("news_1" to setOf("planet1")), result.sharedViewInIds)
        assertEquals(listOf(team), result.shareTargets.teams)
        assertEquals(listOf(team), result.shareTargets.enterprises)
        assertEquals(team, result.shareTargets.community)

        coVerify { userRepository.getUserModel() }
        coVerify { voicesRepository.getPlanetMessageShares("planet1") }
        coVerify { chatRepository.getChatHistoryForUser("Test User") }
        coVerify { teamsRepository.getTeamSummaries("user123") }

        job.cancel()
    }

    @Test
    fun `searchChats filters allChats correctly and empty query resets filtered list`() = runTest {
        val chat1 = ChatHistory().apply { title = "Chat 1" }
        val chat2 = ChatHistory().apply { title = "Chat 2" }

        coEvery { chatRepository.getChatHistoryForUser(any()) } returns listOf(chat1, chat2)
        every { configurationsRepository.getCommunityConfiguration() } returns CommunityConfiguration("", "", null)

        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()

        viewModel.searchChats("Chat 1", isFullSearch = false, isQuestion = false)
        testScheduler.advanceUntilIdle()
        assertEquals(1, viewModel.filteredChats.value.size)
        assertEquals("Chat 1", viewModel.filteredChats.value[0].title)

        viewModel.searchChats("", isFullSearch = false, isQuestion = false)
        testScheduler.advanceUntilIdle()
        assertEquals(2, viewModel.filteredChats.value.size)
    }

    @Test
    fun `reloading chat history keeps the active search applied`() = runTest {
        val chat1 = ChatHistory().apply { title = "Chat 1" }
        val chat2 = ChatHistory().apply { title = "Chat 2" }
        val chat3 = ChatHistory().apply { title = "Chat 1 follow-up" }

        coEvery { chatRepository.getChatHistoryForUser(any()) } returns listOf(chat1, chat2)
        every { configurationsRepository.getCommunityConfiguration() } returns CommunityConfiguration("", "", null)

        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()
        viewModel.searchChats("Chat 1", isFullSearch = false, isQuestion = false)
        testScheduler.advanceUntilIdle()

        // A reload (return to the screen or a realtime update) brings in a new matching chat
        coEvery { chatRepository.getChatHistoryForUser(any()) } returns listOf(chat1, chat2, chat3)
        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("Chat 1", "Chat 1 follow-up"), viewModel.filteredChats.value.map { it.title })
    }

    @Test
    fun `clearing the search before a reload restores the full list`() = runTest {
        val chat1 = ChatHistory().apply { title = "Chat 1" }
        val chat2 = ChatHistory().apply { title = "Chat 2" }

        coEvery { chatRepository.getChatHistoryForUser(any()) } returns listOf(chat1, chat2)
        every { configurationsRepository.getCommunityConfiguration() } returns CommunityConfiguration("", "", null)

        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()
        viewModel.searchChats("Chat 1", isFullSearch = true, isQuestion = true)
        testScheduler.advanceUntilIdle()

        // A fresh ChatHistoryFragment pushes its empty search box before its reload lands
        viewModel.searchChats("", isFullSearch = false, isQuestion = false)
        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("Chat 1", "Chat 2"), viewModel.filteredChats.value.map { it.title })
    }

    @Test
    fun `loadChatHistoryScreenData uses cached data and handles nulls gracefully`() = runTest {
        val cachedUser = mockk<UserEntity>(relaxed = true)
        val conversation = ChatHistory().apply {
            createdDate = "123"
            updatedDate = "123"
        }
        val news = NewsShare("news_1", """[{"_id":"planet1"}]""")
        every { chatRepository.extractSharedViewInIds(listOf(news)) } returns mapOf("news_1" to setOf("planet1"))

        coEvery { userRepository.getUserModel() } returns cachedUser
        coEvery { cachedUser.planetCode } returns "planet2"
        coEvery { cachedUser.name } returns "Cached User"
        coEvery { voicesRepository.getPlanetMessageShares("planet2") } returns listOf(news)
        coEvery { chatRepository.getChatHistoryForUser("Cached User") } returns listOf(conversation)
        coEvery { teamsRepository.getTeamSummaries(any()) } returns emptyList()
        coEvery { teamsRepository.getShareableEnterpriseSummaries(any()) } returns emptyList()
        every { configurationsRepository.getCommunityConfiguration() } returns CommunityConfiguration("parent1", "community1", null)

        // First call to populate cache
        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()

        // Clear mocks to verify cache usage
        io.mockk.clearMocks(userRepository, teamsRepository, voicesRepository, chatRepository, answers = false)

        val job = launch(testDispatcher) {
            viewModel.screenData.collect {}
        }

        // Second call should use cache
        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()

        val result = viewModel.screenData.value
        org.junit.Assert.assertNotNull(result)
        result!!

        assertEquals(cachedUser, result.currentUser)
        assertEquals(listOf(conversation), result.chatHistory)
        assertEquals(mapOf("news_1" to setOf("planet1")), result.sharedViewInIds)

        coVerify(exactly = 0) { userRepository.getUserModel() }
        coVerify(exactly = 0) { teamsRepository.getTeamSummaries(any()) }

        job.cancel()
    }

    @Test
    fun `loadChatHistoryScreenData with a null current user still produces screen data`() = runTest {
        val conversation = ChatHistory().apply {
            createdDate = "123"
            updatedDate = "123"
        }
        val news = NewsShare("news_1", """[{"_id":"planet1"}]""")
        every { chatRepository.extractSharedViewInIds(listOf(news)) } returns mapOf("news_1" to setOf("planet1"))

        coEvery { userRepository.getUserModel() } returns null
        coEvery { voicesRepository.getPlanetMessageShares(null) } returns listOf(news)
        coEvery { chatRepository.getChatHistoryForUser(null) } returns listOf(conversation)
        coEvery { teamsRepository.getTeamSummaries(null) } returns emptyList()
        coEvery { teamsRepository.getShareableEnterpriseSummaries(null) } returns emptyList()
        every { configurationsRepository.getCommunityConfiguration() } returns CommunityConfiguration("parent1", "community1", null)

        val job = launch(testDispatcher) {
            viewModel.screenData.collect {}
        }

        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()

        val result = viewModel.screenData.value
        org.junit.Assert.assertNotNull(result)
        result!!

        assertNull(result.currentUser)
        assertEquals(listOf(conversation), result.chatHistory)
        assertEquals(mapOf("news_1" to setOf("planet1")), result.sharedViewInIds)

        coVerify { userRepository.getUserModel() }

        job.cancel()
    }

    @Test
    fun `two consecutive loadChatHistoryScreenData calls read getCommunityConfiguration twice`() = runTest {
        every { configurationsRepository.getCommunityConfiguration() } returns CommunityConfiguration("parent1", "community1", null)

        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()

        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()

        verify(exactly = 2) { configurationsRepository.getCommunityConfiguration() }
    }

    @Test
    fun `shareChatToVoices emits AlreadyShared when previously shared`() = runTest {
        val chatId = "chat_123"
        val viewInId = "view_456"
        val payload = hashMapOf<String?, String>("test" to "data")

        coEvery { voicesRepository.isAlreadyShared(chatId, viewInId) } returns true

        val emissions = mutableListOf<ChatViewModel.ShareChatResult>()
        val job = launch(testDispatcher) {
            viewModel.shareResult.collect { emissions.add(it) }
        }

        viewModel.shareChatToVoices(chatId, viewInId, payload)
        testScheduler.advanceUntilIdle()

        assertEquals(1, emissions.size)
        assertTrue(emissions[0] is ChatViewModel.ShareChatResult.AlreadyShared)

        coVerify(exactly = 1) { voicesRepository.isAlreadyShared(chatId, viewInId) }
        coVerify(exactly = 0) { voicesRepository.createNews(any(), any(), any()) }

        job.cancel()
    }

    @Test
    fun `shareChatToVoices emits Shared when successfully creates news`() = runTest {
        val chatId = "chat_123"
        val viewInId = "view_456"
        val payload = hashMapOf<String?, String>("test" to "data")
        val createdNews = News().apply { id = "news_123" }

        coEvery { voicesRepository.isAlreadyShared(chatId, viewInId) } returns false
        coEvery { voicesRepository.createNews(payload, any(), null) } returns createdNews

        val emissions = mutableListOf<ChatViewModel.ShareChatResult>()
        val job = launch(testDispatcher) {
            viewModel.shareResult.collect { emissions.add(it) }
        }

        viewModel.shareChatToVoices(chatId, viewInId, payload)
        testScheduler.advanceUntilIdle()

        assertEquals(1, emissions.size)
        assertTrue(emissions[0] is ChatViewModel.ShareChatResult.Shared)
        val result = emissions[0] as ChatViewModel.ShareChatResult.Shared
        assertEquals(createdNews, result.news)
        assertEquals(chatId, result.chatId)

        coVerify(exactly = 1) { voicesRepository.isAlreadyShared(chatId, viewInId) }
        coVerify(exactly = 1) { voicesRepository.createNews(payload, any(), null) }

        job.cancel()
    }

    @Test
    fun `viewModel fetchAiProviders proxies to chatRepository`() = runTest {
        val serverUrl = "https://example.com"
        val expectedProviders = mapOf("provider1" to true, "provider2" to false)
        coEvery { chatRepository.fetchAiProviders(serverUrl) } returns expectedProviders

        viewModel.fetchAiProviders(serverUrl)
        testScheduler.advanceUntilIdle()

        assertEquals(expectedProviders, viewModel.aiProviders.value)
        assertEquals(false, viewModel.aiProvidersError.value)
        assertEquals(false, viewModel.aiProvidersLoading.value)
        coVerify(exactly = 1) { chatRepository.fetchAiProviders(serverUrl) }
    }

    @Test
    fun `viewModel getLatestRev proxies to chatRepository`() = runTest {
        val id = "chat123"
        val expectedRev = "1-abc"
        coEvery { chatRepository.getLatestRev(id) } returns expectedRev

        val result = viewModel.getLatestRev(id)
        assertEquals(expectedRev, result)
        coVerify(exactly = 1) { chatRepository.getLatestRev(id) }
    }

    @Test
    fun `viewModel sendNewChatRequest proxies to chatRepository`() = runTest {
        val query = "hello"
        val userName = "User"
        val aiProvider = AiProvider("model1", "provider1")
        val expectedResult = ChatResult.Success("response", "chat123", "1-abc")
        coEvery { chatRepository.sendNewChatRequest(query, userName, aiProvider) } returns expectedResult

        val result = viewModel.sendNewChatRequest(query, userName, aiProvider)
        assertEquals(expectedResult, result)
        coVerify(exactly = 1) { chatRepository.sendNewChatRequest(query, userName, aiProvider) }
    }

    @Test
    fun `viewModel sendContinueChatRequest proxies to chatRepository`() = runTest {
        val query = "hello again"
        val userName = "User"
        val aiProvider = AiProvider("model1", "provider1")
        val id = "chat123"
        val rev = "1-abc"
        val expectedResult = ChatResult.Success("response", id, "2-def")
        coEvery { chatRepository.sendContinueChatRequest(query, userName, aiProvider, id, rev) } returns expectedResult

        val result = viewModel.sendContinueChatRequest(query, userName, aiProvider, id, rev)
        assertEquals(expectedResult, result)
        coVerify(exactly = 1) { chatRepository.sendContinueChatRequest(query, userName, aiProvider, id, rev) }
    }

    @Test
    fun `viewModel getUserById proxies to userRepository`() = runTest {
        val userId = "user123"
        val expectedUser = UserEntity(_id = userId, name = "Test User")
        coEvery { userRepository.getUserById(userId) } returns expectedUser

        val result = viewModel.getUserById(userId)
        assertEquals(expectedUser, result)
        coVerify(exactly = 1) { userRepository.getUserById(userId) }
    }

    @Test
    fun `viewModel chatUiState correctly combines state flows`() = runTest {
        val job = launch(testDispatcher) {
            viewModel.chatUiState.collect {}
        }

        testScheduler.advanceUntilIdle()

        // Initial state
        var currentState = viewModel.chatUiState.value
        assertEquals(null, currentState.selectedChatHistory)
        assertEquals(null, currentState.selectedAiProvider)
        assertEquals("", currentState.selectedId)
        assertEquals("", currentState.selectedRev)
        assertEquals(null, currentState.aiProviders)
        assertEquals(false, currentState.aiProvidersLoading)
        assertEquals(false, currentState.aiProvidersError)

        // Update states
        val history = listOf(Conversation().apply { query = "q"; response = "r" })
        viewModel.setSelectedChatHistory(history)
        viewModel.setSelectedAiProvider("OpenAI")
        viewModel.setSelectedId("chat123")
        viewModel.setSelectedRev("1-abc")
        viewModel.setAiProviders(mapOf("OpenAI" to true))
        viewModel.setAiProvidersLoading(true)
        viewModel.setAiProvidersError(true)

        testScheduler.advanceUntilIdle()

        currentState = viewModel.chatUiState.value
        assertEquals(history, currentState.selectedChatHistory)
        assertEquals("OpenAI", currentState.selectedAiProvider)
        assertEquals("chat123", currentState.selectedId)
        assertEquals("1-abc", currentState.selectedRev)
        assertEquals(mapOf("OpenAI" to true), currentState.aiProviders)
        assertEquals(true, currentState.aiProvidersLoading)
        assertEquals(true, currentState.aiProvidersError)

        job.cancel()
    }

    @Test
    fun `both news and chat history reads start concurrently before either completes`() = runTest {
        val user = UserEntity(_id = "user123", planetCode = "planet1", name = "Test User")
        coEvery { userRepository.getUserModel() } returns user
        every { configurationsRepository.getCommunityConfiguration() } returns CommunityConfiguration("parent1", "community1", null)

        val newsGate = CompletableDeferred<List<NewsShare>>()
        val historyGate = CompletableDeferred<List<ChatHistory>>()

        var newsStarted = false
        var historyStarted = false

        coEvery { voicesRepository.getPlanetMessageShares("planet1") } coAnswers {
            newsStarted = true
            newsGate.await()
        }
        coEvery { chatRepository.getChatHistoryForUser("Test User") } coAnswers {
            historyStarted = true
            historyGate.await()
        }

        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()

        assertTrue(newsStarted)
        assertTrue(historyStarted)

        newsGate.complete(emptyList())
        historyGate.complete(emptyList())
        testScheduler.advanceUntilIdle()

        org.junit.Assert.assertNotNull(viewModel.screenData.value)
    }

    @Test
    fun `exception in one read is retried by RetryUtils and does not cancel viewModelScope`() = runTest {
        val user = UserEntity(_id = "user123", planetCode = "planet1", name = "Test User")
        coEvery { userRepository.getUserModel() } returns user
        every { configurationsRepository.getCommunityConfiguration() } returns CommunityConfiguration("parent1", "community1", null)

        var attemptCount = 0
        coEvery { voicesRepository.getPlanetMessageShares("planet1") } coAnswers {
            attemptCount++
            if (attemptCount <= 3) {
                throw RuntimeException("Temporary read failure")
            } else {
                emptyList()
            }
        }
        coEvery { chatRepository.getChatHistoryForUser("Test User") } returns emptyList()

        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()

        assertEquals(3, attemptCount)
        assertNull(viewModel.screenData.value)

        viewModel.loadChatHistoryScreenData()
        testScheduler.advanceUntilIdle()

        assertEquals(4, attemptCount)
        org.junit.Assert.assertNotNull(viewModel.screenData.value)
    }

    @Test
    fun `sendChat keeps the request alive and reports the result through chatRequest`() = runTest(testDispatcher) {
        val aiProvider = AiProvider("model1", "provider1")
        val reply = CompletableDeferred<ChatResult>()
        coEvery { chatRepository.sendNewChatRequest("hi", "User", aiProvider, "Course \"Intro\"", any()) } coAnswers { reply.await() }

        assertTrue(viewModel.sendChat("hi", "Course \"Intro\"", "User", aiProvider, "", "", refreshRev = false))
        testDispatcher.scheduler.advanceUntilIdle()

        val sending = viewModel.chatRequest.value as ChatRequestState.Sending
        assertEquals("hi", sending.query)
        assertFalse(viewModel.sendChat("again", null, "User", aiProvider, "", "", refreshRev = false))

        val success = ChatResult.Success("hello", "chat1", "1-a")
        reply.complete(success)
        testDispatcher.scheduler.advanceUntilIdle()

        val done = viewModel.chatRequest.value as ChatRequestState.Done
        assertEquals(sending.requestId, done.requestId)
        assertEquals("hi", done.query)
        assertEquals(success, done.result)

        viewModel.consumeChatResult(done.requestId)
        assertEquals(ChatRequestState.Idle, viewModel.chatRequest.value)
        coVerify(exactly = 1) { chatRepository.sendNewChatRequest("hi", "User", aiProvider, "Course \"Intro\"", any()) }
    }

    @Test
    fun `sendChat continues with the latest rev and falls back to the known rev`() = runTest(testDispatcher) {
        val aiProvider = AiProvider("model1", "provider1")
        coEvery { chatRepository.getLatestRev("chat1") } throws RuntimeException("offline")
        coEvery { chatRepository.sendContinueChatRequest(any(), any(), any(), any(), any(), any()) } returns ChatResult.Success("r", "chat1", "3-c")

        viewModel.sendChat("q", null, "User", aiProvider, "chat1", "2-b", refreshRev = true)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { chatRepository.sendContinueChatRequest("q", "User", aiProvider, "chat1", "2-b", any()) }
        assertTrue(viewModel.chatRequest.value is ChatRequestState.Done)
    }

    @Test
    fun `sendChat turns an exception into an error result`() = runTest(testDispatcher) {
        val aiProvider = AiProvider("model1", "provider1")

        viewModel.sendChat("q", null, "User", aiProvider, "", "", refreshRev = false) {
            throw IllegalStateException("no server")
        }
        testDispatcher.scheduler.advanceUntilIdle()

        val done = viewModel.chatRequest.value as ChatRequestState.Done
        assertEquals(ChatResult.Error("no server"), done.result)
    }

    @Test
    fun `fetchAiProviders shows the saved list at once and refreshes it without loading`() = runTest(testDispatcher) {
        val fresh = CompletableDeferred<Map<String, Boolean>?>()
        io.mockk.every { chatRepository.getCachedAiProviders() } returns mapOf("openai" to true)
        coEvery { chatRepository.fetchAiProviders("https://example.com") } coAnswers { fresh.await() }

        viewModel.fetchAiProviders("https://example.com")

        assertEquals(mapOf("openai" to true), viewModel.aiProviders.value)
        assertFalse(viewModel.aiProvidersLoading.value)

        fresh.complete(mapOf("openai" to true, "gemini" to true))
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(mapOf("openai" to true, "gemini" to true), viewModel.aiProviders.value)
        assertFalse(viewModel.aiProvidersLoading.value)
    }

    @Test
    fun `fetchAiProviders keeps the saved list when the refresh fails`() = runTest(testDispatcher) {
        io.mockk.every { chatRepository.getCachedAiProviders() } returns mapOf("openai" to true)
        coEvery { chatRepository.fetchAiProviders(any()) } returns null

        viewModel.fetchAiProviders("https://example.com")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(mapOf("openai" to true), viewModel.aiProviders.value)
        assertFalse(viewModel.aiProvidersError.value)
    }

    @Test
    fun `fetchAiProviders without a saved list loads and reports a failure`() = runTest(testDispatcher) {
        val fresh = CompletableDeferred<Map<String, Boolean>?>()
        coEvery { chatRepository.fetchAiProviders(any()) } coAnswers { fresh.await() }

        viewModel.fetchAiProviders("https://example.com")
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.aiProvidersLoading.value)

        fresh.complete(null)
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(viewModel.aiProvidersLoading.value)
        assertTrue(viewModel.aiProvidersError.value)
    }

    @Test
    fun `fetchAiProviders refreshes once`() = runTest(testDispatcher) {
        coEvery { chatRepository.fetchAiProviders(any()) } returns mapOf("openai" to true)

        viewModel.fetchAiProviders("https://example.com")
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.fetchAiProviders("https://example.com")
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { chatRepository.fetchAiProviders(any()) }
    }

    @Test
    fun `sendChat carries the streamed reply so far in Sending`() = runTest(testDispatcher) {
        val aiProvider = AiProvider("openai", "gpt")
        val reply = CompletableDeferred<ChatResult>()
        coEvery { chatRepository.sendNewChatRequest("hi", "User", aiProvider, null, any()) } coAnswers {
            arg<(String) -> Unit>(4).invoke("Hel")
            arg<(String) -> Unit>(4).invoke("Hello")
            reply.await()
        }

        viewModel.sendChat("hi", null, "User", aiProvider, "", "", refreshRev = false)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Hello", (viewModel.chatRequest.value as ChatRequestState.Sending).reply)

        reply.complete(ChatResult.Success("Hello", "chat1", "1-a"))
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.chatRequest.value is ChatRequestState.Done)
    }
}

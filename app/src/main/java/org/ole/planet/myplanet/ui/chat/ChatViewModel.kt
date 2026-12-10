package org.ole.planet.myplanet.ui.chat

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.model.AiProvider
import org.ole.planet.myplanet.model.ChatHistory
import org.ole.planet.myplanet.model.ChatMessage
import org.ole.planet.myplanet.model.ChatShareTargets
import org.ole.planet.myplanet.model.Conversation
import org.ole.planet.myplanet.model.News
import org.ole.planet.myplanet.model.NewsShare
import org.ole.planet.myplanet.model.TeamSummary
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.ChatRepository
import org.ole.planet.myplanet.repository.ChatResult
import org.ole.planet.myplanet.repository.ChatSearchMode
import org.ole.planet.myplanet.repository.ConfigurationsRepository
import org.ole.planet.myplanet.repository.TeamsShareRepository
import org.ole.planet.myplanet.repository.UserReadRepository
import org.ole.planet.myplanet.repository.VoicesShareRepository
import org.ole.planet.myplanet.services.sync.RealtimeSyncManager
import org.ole.planet.myplanet.utils.ChatSearch
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.RetryUtils

data class ChatUiState(
    val selectedChatHistory: List<Conversation>? = null,
    val selectedAiProvider: String? = null,
    val selectedId: String = "",
    val selectedRev: String = "",
    val aiProviders: Map<String, Boolean>? = null,
    val aiProvidersLoading: Boolean = false,
    val aiProvidersError: Boolean = false
)

sealed class ChatRequestState {
    object Idle : ChatRequestState()
    data class Sending(val requestId: Long, val query: String, val reply: String = "") : ChatRequestState()
    data class Done(val requestId: Long, val query: String, val result: ChatResult) : ChatRequestState()
}
@HiltViewModel
class ChatViewModel @Inject constructor(
    private val chatRepository: ChatRepository,
    private val userRepository: UserReadRepository,
    private val teamsRepository: TeamsShareRepository,
    private val voicesRepository: VoicesShareRepository,
    private val dispatcherProvider: DispatcherProvider,
    private val realtimeSyncManager: RealtimeSyncManager,
    private val configurationsRepository: ConfigurationsRepository
) : ViewModel() {
    private val paginator = ChatConversationPaginator(dispatcherProvider)
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal val allConversations: List<Conversation> get() = paginator.allConversations
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal val loadedCount: Int get() = paginator.loadedCount
    private var allChats: List<ChatHistory> = emptyList()
    private var searchIndex: ChatSearch.Index? = null
    private val _refreshChatSignal = MutableSharedFlow<Unit>(replay = 1)
    val refreshChatSignal: SharedFlow<Unit> = _refreshChatSignal.asSharedFlow()
    init {
        _refreshChatSignal.tryEmit(Unit)
        viewModelScope.launch {
            realtimeSyncManager.updatesFor("chats")
                .collect { update ->
                    if (update.shouldRefreshUI) {
                        _refreshChatSignal.emit(Unit)
                    }
                }
        }
    }
    private var loadDataJob: kotlinx.coroutines.Job? = null
    private var searchJob: kotlinx.coroutines.Job? = null
    private var lastQuery = ""
    private var lastFullSearch = false
    private var lastQuestion = false
    sealed class ShareChatResult {
        object AlreadyShared : ShareChatResult()
        data class Shared(val news: News, val chatId: String) : ShareChatResult()
    }
    private val _shareResult = Channel<ShareChatResult>(Channel.BUFFERED)
    val shareResult: Flow<ShareChatResult> = _shareResult.receiveAsFlow()
    private val _screenData = MutableStateFlow<ChatHistoryScreenData?>(null)
    val screenData: StateFlow<ChatHistoryScreenData?> = _screenData.asStateFlow()
    private val _filteredChats = MutableStateFlow<List<ChatHistory>>(emptyList())
    val filteredChats: StateFlow<List<ChatHistory>> = _filteredChats.asStateFlow()
    private var cachedUser: UserEntity? = null
    private var cachedShareTargets: ChatShareTargets? = null
    private val _selectedChatHistory = MutableStateFlow<List<Conversation>?>(null)
    val selectedChatHistory: StateFlow<List<Conversation>?> = _selectedChatHistory.asStateFlow()
    private val _selectedId = MutableStateFlow("")
    val selectedId: StateFlow<String> = _selectedId.asStateFlow()
    private val _selectedRev = MutableStateFlow("")
    val selectedRev: StateFlow<String> = _selectedRev.asStateFlow()
    private val _selectedAiProvider = MutableStateFlow<String?>(null)
    val selectedAiProvider: StateFlow<String?> = _selectedAiProvider.asStateFlow()
    private val _aiProviders = MutableStateFlow<Map<String, Boolean>?>(null)
    val aiProviders: StateFlow<Map<String, Boolean>?> = _aiProviders.asStateFlow()
    private val _aiProvidersLoading = MutableStateFlow(false)
    val aiProvidersLoading: StateFlow<Boolean> = _aiProvidersLoading.asStateFlow()
    private val _aiProvidersError = MutableStateFlow(false)
    val aiProvidersError: StateFlow<Boolean> = _aiProvidersError.asStateFlow()
    private val aiProvidersFlow = combine(_aiProviders, _aiProvidersLoading, _aiProvidersError) { providers, loading, error ->
        Triple(providers, loading, error)
    }
    val chatUiState: StateFlow<ChatUiState> = combine(
        _selectedChatHistory,
        _selectedAiProvider,
        _selectedId,
        _selectedRev,
        aiProvidersFlow
    ) { history, aiProvider, id, rev, aiState ->
        ChatUiState(
            selectedChatHistory = history,
            selectedAiProvider = aiProvider,
            selectedId = id,
            selectedRev = rev,
            aiProviders = aiState.first,
            aiProvidersLoading = aiState.second,
            aiProvidersError = aiState.third
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ChatUiState())
    fun loadChatHistoryScreenData() {
        val config = configurationsRepository.getCommunityConfiguration()
        loadDataJob?.cancel()
        loadDataJob = viewModelScope.launch {
            val result = RetryUtils.retry(maxAttempts = 3, delayMs = 2000L) {
                val currentUser = cachedUser ?: userRepository.getUserModel().also { cachedUser = it }
                val (shares, chatHistory) = coroutineScope {
                    val newsDeferred = async { voicesRepository.getPlanetMessageShares(currentUser?.planetCode) }
                    val historyDeferred = async { chatRepository.getChatHistoryForUser(currentUser?.name) }
                    Pair(newsDeferred.await(), historyDeferred.await())
                }
                val targets = cachedShareTargets ?: loadShareTargets(config.parentCode, config.communityName, currentUser?._id).also { cachedShareTargets = it }
                allChats = chatHistory
                searchIndex = null
                val sharedViewInIds = withContext(dispatcherProvider.default) {
                    chatRepository.extractSharedViewInIds(shares)
                }
                ChatHistoryScreenData(currentUser, chatHistory, targets, sharedViewInIds)
            }
            result?.let { data ->
                _screenData.value = data
                applySearch()
            }
        }
    }
    fun searchChats(query: String, isFullSearch: Boolean, isQuestion: Boolean) {
        lastQuery = query
        lastFullSearch = isFullSearch
        lastQuestion = isQuestion
        applySearch()
    }

    private fun applySearch() {
        searchJob?.cancel()
        if (lastQuery.isBlank()) {
            _filteredChats.value = allChats
            return
        }
        val query = lastQuery
        val mode = if (!lastFullSearch) {
            ChatSearchMode.TITLE
        } else if (lastQuestion) {
            ChatSearchMode.QUESTION
        } else {
            ChatSearchMode.RESPONSE
        }
        searchJob = viewModelScope.launch {
            val index = searchIndex ?: ChatSearch.Index(allChats).also { searchIndex = it }
            _filteredChats.value = ChatSearch.search(query, mode, index, dispatcherProvider.default)
        }
    }
    private suspend fun loadShareTargets(parentCode: String?, communityName: String?, userId: String?): ChatShareTargets {
        val teams = teamsRepository.getTeamSummaries(userId)
        val enterprises = teamsRepository.getShareableEnterpriseSummaries(userId)
        val communityId = if (!communityName.isNullOrBlank() && !parentCode.isNullOrBlank()) {
            "$communityName@$parentCode"
        } else {
            null
        }
        val community = communityId?.let { id ->
            teamsRepository.getTeamSummaryById(id) ?: TeamSummary(
                _id = id,
                name = communityName ?: "",
                teamType = null,
                teamPlanetCode = null,
                createdDate = null,
                type = null,
                status = null,
                teamId = null,
                description = null,
                services = null,
                rules = null
            )
        }
        return ChatShareTargets(community, teams, enterprises)
    }
    suspend fun parseAndBuildInitialPage(newsConversations: String?): List<ChatMessage> = paginator.parseAndBuildInitialPage(newsConversations)
    fun processChatHistory(conversations: List<Conversation>): List<ChatMessage> = paginator.processChatHistory(conversations)
    fun loadMoreConversations(): Pair<List<ChatMessage>, Boolean> = paginator.loadMoreConversations()
    fun clearPaginationState() = paginator.clearPaginationState()
    fun setSelectedChatHistory(conversations: List<Conversation>) {
        _selectedChatHistory.value = conversations
    }
    fun setSelectedId(id: String) {
        _selectedId.value = id
    }
    fun setSelectedRev(rev: String) {
        _selectedRev.value = rev
    }
    fun setSelectedAiProvider(aiProvider: String?) {
        _selectedAiProvider.value = aiProvider
    }
    suspend fun restoreChat(chatId: String, userName: String?, hideCourseContext: Boolean = false): Boolean {
        val chat = chatRepository.getChatHistoryForUser(userName).firstOrNull { it._id == chatId } ?: return false
        val conversations = chat.conversations.orEmpty()
        _selectedChatHistory.value = if (hideCourseContext) {
            conversations.map { turn ->
                Conversation().apply {
                    query = stripCourseContext(turn.query)
                    response = turn.response
                }
            }
        } else {
            conversations
        }
        _selectedId.value = chatId
        _selectedRev.value = chat._rev.orEmpty()
        _selectedAiProvider.value = chat.aiProvider
        return true
    }
    fun setAiProviders(providers: Map<String, Boolean>?) {
        _aiProviders.value = providers
    }
    fun setAiProvidersLoading(isLoading: Boolean) {
        _aiProvidersLoading.value = isLoading
    }
    fun setAiProvidersError(hasError: Boolean) {
        _aiProvidersError.value = hasError
    }
    fun clearChatState() {
        _selectedChatHistory.value = null
        _selectedId.value = ""
        _selectedRev.value = ""
        _selectedAiProvider.value = null
    }
    fun shouldFetchAiProviders(): Boolean {
        return _aiProviders.value == null && !_aiProvidersLoading.value
    }
    fun shareChatToVoices(chatId: String, viewInId: String, payload: HashMap<String?, String>) {
        viewModelScope.launch {
            if (voicesRepository.isAlreadyShared(chatId, viewInId)) {
                _shareResult.send(ShareChatResult.AlreadyShared)
            } else {
                val news = voicesRepository.createNews(payload, cachedUser, null)
                _shareResult.send(ShareChatResult.Shared(news, chatId))
            }
        }
    }
    private var providersJob: kotlinx.coroutines.Job? = null
    private var providersRefreshed = false
    
    fun fetchAiProviders(serverUrl: String, cachedProviders: Map<String, Boolean>? = null) {
        if (providersRefreshed || providersJob?.isActive == true) {
            return
        }
        if (_aiProviders.value == null) {
            (chatRepository.getCachedAiProviders() ?: cachedProviders)?.let { setAiProviders(it) }
        }
        setAiProvidersError(false)
        setAiProvidersLoading(_aiProviders.value == null)

        providersJob = viewModelScope.launch {
            val providers = try {
                chatRepository.fetchAiProviders(serverUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (providers != null && providers.values.any { it }) {
                providersRefreshed = true
                setAiProviders(providers)
            } else if (_aiProviders.value == null) {
                if (cachedProviders != null) {
                    setAiProviders(cachedProviders)
                } else {
                    setAiProvidersError(true)
                }
            }
            setAiProvidersLoading(false)
        }
    }
    suspend fun getLatestRev(id: String): String? {
        return chatRepository.getLatestRev(id)
    }

    private val _chatRequest = MutableStateFlow<ChatRequestState>(ChatRequestState.Idle)
    val chatRequest: StateFlow<ChatRequestState> = _chatRequest.asStateFlow()
    private var nextRequestId = 0L

    fun sendChat(query: String, context: String?, userName: String?, aiProvider: AiProvider,
        conversationId: String, rev: String, refreshRev: Boolean, beforeSend: suspend () -> Unit = {}
    ): Boolean {
        if (_chatRequest.value is ChatRequestState.Sending) return false
        val requestId = ++nextRequestId
        _chatRequest.value = ChatRequestState.Sending(requestId, query)
        viewModelScope.launch {
            val result = try {
                beforeSend()
                val onText: (String) -> Unit = { reply ->
                    _chatRequest.update { state ->
                        if (state.isSending(requestId)) ChatRequestState.Sending(requestId, query, reply) else state
                    }
                }
                if (conversationId.isEmpty()) {
                    chatRepository.sendNewChatRequest(query, userName, aiProvider, context, onText)
                } else {
                    val latestRev = if (refreshRev) {
                        try {
                            chatRepository.getLatestRev(conversationId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        } ?: rev
                    } else {
                        rev
                    }
                    chatRepository.sendContinueChatRequest(query, userName, aiProvider, conversationId, latestRev, onText)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ChatResult.Error(e.message ?: "")
            }
            _chatRequest.value = ChatRequestState.Done(requestId, query, result)
        }
        return true
    }

    private fun ChatRequestState.isSending(requestId: Long) =
        this is ChatRequestState.Sending && this.requestId == requestId

    fun consumeChatResult(requestId: Long) {
        val state = _chatRequest.value
        if (state is ChatRequestState.Done && state.requestId == requestId) {
            _chatRequest.value = ChatRequestState.Idle
        }
    }
    suspend fun sendNewChatRequest(query: String, userName: String?, aiProvider: AiProvider): ChatResult {
        return chatRepository.sendNewChatRequest(query, userName, aiProvider)
    }
    suspend fun sendContinueChatRequest(query: String, userName: String?, aiProvider: AiProvider, id: String, rev: String): ChatResult {
        return chatRepository.sendContinueChatRequest(query, userName, aiProvider, id, rev)
    }
    suspend fun getUserById(userId: String): UserEntity? {
        return userRepository.getUserById(userId)
    }
    fun extractSharedViewInIds(shares: List<NewsShare>): Map<String, Set<String>> {
        return chatRepository.extractSharedViewInIds(shares)
    }

    companion object {
        private const val COURSE_CONTEXT_START = "[Context: "
        private const val COURSE_CONTEXT_END = "]\n\n"

        fun stripCourseContext(query: String?): String? {
            if (query == null || !query.startsWith(COURSE_CONTEXT_START)) return query
            val end = query.indexOf(COURSE_CONTEXT_END)
            return if (end < 0) query else query.substring(end + COURSE_CONTEXT_END.length)
        }
    }
}

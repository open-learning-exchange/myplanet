package org.ole.planet.myplanet.ui.chat

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.children
import androidx.core.view.isNotEmpty
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.MainApplication
import org.ole.planet.myplanet.MainApplication.Companion.isPrimaryServerReachable
import org.ole.planet.myplanet.MainApplication.Companion.isServerReachable
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseBindingFragment
import org.ole.planet.myplanet.databinding.FragmentChatDetailBinding
import org.ole.planet.myplanet.model.AiProvider
import org.ole.planet.myplanet.model.ChatMessage
import org.ole.planet.myplanet.model.Conversation
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.ChatResult
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.services.sync.ServerUrlMapper
import org.ole.planet.myplanet.ui.dashboard.DashboardActivity
import org.ole.planet.myplanet.utils.DialogUtils
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.GsonUtils
import org.ole.planet.myplanet.utils.TextRevealer
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.collectWhenStarted
import org.ole.planet.myplanet.utils.hasPermission
import org.ole.planet.myplanet.utils.showPermissionDeniedFeedback

@AndroidEntryPoint
class ChatDetailFragment : BaseBindingFragment<FragmentChatDetailBinding>(FragmentChatDetailBinding::inflate) {
    private lateinit var mAdapter: ChatAdapter
    private val sharedViewModel: ChatViewModel by activityViewModels()
    private lateinit var messageTextWatcher: TextWatcher
    private var _id: String = ""
    private var _rev: String = ""
    private var currentID: String = ""
    private var aiName: String = ""
    private var aiModel: String = ""
    var user: UserEntity? = null

    private var lastChatHistory: List<Conversation>? = null
    private var hasRenderedHistory = false
    private var lastAiProvider: String? = null
    private var lastAiProvidersLoading: Boolean? = null
    private var lastAiProvidersError: Boolean? = null
    private var lastAiProviders: Map<String, Boolean>? = null

    private var cachedRawModelsString: String? = null
    private var cachedModelsMap: Map<String, String>? = null

    private var isUserLoaded = false
    private var isAiUnavailable = false
    private var newsId: String? = null
    private var loadingJob: Job? = null
    private var courseTitle: String? = null
    private var stepTitle: String? = null
    private var stepDescription: String? = null
    private var stepNumber: Int = 0
    private var stepId: String? = null
    private var selectedText: String? = null
    private var hasCourseContext = false
    private var contextIncluded = false
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private var textBeforeVoice: String = ""
    private var pendingQueryShown = false
    private var handledRequestId = -1L
    private var newsConversationLoaded = false

    private val requestMicPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startSpeechToText()
            } else {
                requireActivity().showPermissionDeniedFeedback(
                    Manifest.permission.RECORD_AUDIO,
                    R.string.microphone_permission_required,
                )
            }
        }

    @Inject
    lateinit var sharedPrefManager: SharedPrefManager
    lateinit var customProgressDialog: DialogUtils.CustomProgressDialog
    @Inject
    lateinit var serverUrlMapper: ServerUrlMapper
    @Inject
    lateinit var dispatcherProvider: DispatcherProvider
    private val serverUrl: String
        get() = sharedPrefManager.getServerUrl()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        courseTitle = arguments?.getString(ARG_COURSE_TITLE)
        stepTitle = arguments?.getString(ARG_STEP_TITLE)
        stepDescription = arguments?.getString(ARG_STEP_DESCRIPTION)
        stepNumber = arguments?.getInt(ARG_STEP_NUMBER, 0) ?: 0
        stepId = arguments?.getString(ARG_STEP_ID)
        selectedText = arguments?.getString(ARG_SELECTED_TEXT)
        hasCourseContext = !courseTitle.isNullOrBlank() || !stepTitle.isNullOrBlank()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val view = super.onCreateView(inflater, container, savedInstanceState)
        customProgressDialog = DialogUtils.CustomProgressDialog(requireContext())
        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (hasCourseContext) {
            sharedViewModel.clearChatState()
        }
        initChatComponents()
        val newsRev = arguments?.getString("newsRev")
        val newsConversations = arguments?.getString("conversations")
        checkAiProviders()
        setupSendButton()
        setupMicButton()
        setupMessageInputListeners()
        if (newsId != null) {
            loadNewsConversations(newsId, newsRev, newsConversations)
        }
        observeUiState()
        view.post { clearChatDetail() }
        if (hasCourseContext) {
            binding.courseContextBanner.visibility = View.VISIBLE
            binding.courseContextBanner.text = buildBannerText()
        }
        val prefill = selectedText
        if (savedInstanceState == null && !prefill.isNullOrBlank()) {
            binding.editGchatMessage.setText(prefill)
            binding.editGchatMessage.setSelection(prefill.length)
        }
    }

    private fun setupMicButton() {
        binding.buttonGchatMic.setOnClickListener {
            if (isListening) {
                stopSpeechToText()
            } else if (requireContext().hasPermission(Manifest.permission.RECORD_AUDIO)) {
                startSpeechToText()
            } else {
                requestMicPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        initSpeechRecognizer()
    }

    private fun initSpeechRecognizer() {
        if (SpeechRecognizer.isRecognitionAvailable(requireContext())) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(requireContext())
            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    _binding?.let { binding ->
                        binding.buttonGchatMic.setColorFilter(ContextCompat.getColor(requireContext(), R.color.md_red_500))
                        binding.textGchatIndicator.text = getString(R.string.voice_to_text)
                        binding.textGchatIndicator.visibility = View.VISIBLE
                    }
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    stopSpeechToText()
                }

                override fun onError(error: Int) {
                    resetListeningUi()
                    val message = when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
                        SpeechRecognizer.ERROR_CLIENT -> "Client side error"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Insufficient permissions"
                        SpeechRecognizer.ERROR_NETWORK -> "Network error"
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
                        SpeechRecognizer.ERROR_NO_MATCH -> "No match"
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "RecognitionService busy"
                        SpeechRecognizer.ERROR_SERVER -> "Error from server"
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech input"
                        else -> "Didn't understand, please try again."
                    }
                    Utilities.toast(requireContext(), message)
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (!matches.isNullOrEmpty()) {
                        val finalMatch = matches[0]
                        val newText = if (textBeforeVoice.isEmpty()) finalMatch else "$textBeforeVoice $finalMatch"
                        _binding?.let { binding ->
                            binding.editGchatMessage.setText(newText)
                            binding.editGchatMessage.setSelection(newText.length)
                        }
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (!matches.isNullOrEmpty()) {
                        val partialMatch = matches[0]
                        val newText = if (textBeforeVoice.isEmpty()) partialMatch else "$textBeforeVoice $partialMatch"
                        _binding?.let { binding ->
                            binding.editGchatMessage.setText(newText)
                            binding.editGchatMessage.setSelection(newText.length)
                        }
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        } else {
            binding.buttonGchatMic.visibility = View.GONE
        }
    }

    private fun startSpeechToText() {
        textBeforeVoice = binding.editGchatMessage.text.toString().trim()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        speechRecognizer?.startListening(intent)
    }

    private fun stopSpeechToText() {
        speechRecognizer?.stopListening()
        resetListeningUi()
    }

    private fun resetListeningUi() {
        isListening = false
        _binding?.let { binding ->
            binding.buttonGchatMic.setColorFilter(ContextCompat.getColor(requireContext(), R.color.md_blue_500))
            binding.textGchatIndicator.visibility = View.GONE
        }
    }

    private fun initChatComponents() {
        isUserLoaded = false
        isAiUnavailable = false
        refreshInputState()
        viewLifecycleOwner.lifecycleScope.launch {
            val userId = sharedPrefManager.getUserId()
            user = sharedViewModel.getUserById(userId)
            isUserLoaded = true
            refreshInputState()
            restoreCourseStepChat()
        }
        mAdapter = ChatAdapter(requireContext(), binding.recyclerGchat) { response, onUpdate, onComplete ->
            val job = viewLifecycleOwner.lifecycleScope.launch {
                TextRevealer.reveal(response, onUpdate)
                onComplete()
            }
            return@ChatAdapter { job.cancel() }
        }
        mAdapter.onLoadMoreClick = ::loadMoreConversations
        binding.recyclerGchat.apply {
            adapter = mAdapter
            (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
            layoutManager = LinearLayoutManager(requireContext())
            isNestedScrollingEnabled = true
            setHasFixedSize(true)
        }
        newsId = arguments?.getString("newsId")
        if (mAdapter.itemCount > 0) {
            binding.recyclerGchat.scrollToPosition(mAdapter.itemCount - 1)
            binding.recyclerGchat.smoothScrollToPosition(mAdapter.itemCount - 1)
        }
    }

    private fun setupSendButton() {
        binding.buttonGchatSend.setOnClickListener {
            val aiProvider = AiProvider(name = aiName, model = aiModel)
            binding.textGchatIndicator.visibility = View.GONE
            if (TextUtils.isEmpty("${binding.editGchatMessage.text}".trim())) {
                binding.textGchatIndicator.visibility = View.VISIBLE
                binding.textGchatIndicator.text = context?.getString(R.string.kindly_enter_message)
            } else {
                val message = "${binding.editGchatMessage.text}".replace("\n", " ")
                if (sharedViewModel.chatRequest.value is ChatRequestState.Sending) return@setOnClickListener
                mAdapter.addQuery(message)
                pendingQueryShown = true
                when {
                    _id.isNotEmpty() -> startChatRequest(message, aiProvider, _id, _rev, refreshRev = true)
                    currentID.isNotEmpty() -> startChatRequest(message, aiProvider, currentID, _rev, refreshRev = false)
                    else -> startChatRequest(message, aiProvider, "", "", refreshRev = false)
                }
                binding.editGchatMessage.text.clear()
                binding.textGchatIndicator.visibility = View.GONE
            }
        }
    }

    private fun setupMessageInputListeners() {
        binding.editGchatMessage.setOnKeyListener { _, _, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.keyCode == KeyEvent.KEYCODE_ENTER && event.isShiftPressed) {
                    binding.editGchatMessage.append("\n")
                    return@setOnKeyListener true
                } else if (event.keyCode == KeyEvent.KEYCODE_ENTER) {
                    binding.buttonGchatSend.performClick()
                    return@setOnKeyListener true
                }
            }
            false
        }
        messageTextWatcher = object : TextWatcher {
            @Suppress("EmptyMethod")
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                binding.textGchatIndicator.visibility = View.GONE
            }
            @Suppress("EmptyMethod")
            override fun afterTextChanged(s: Editable?) {}
        }
        binding.editGchatMessage.addTextChangedListener(messageTextWatcher)
    }

    private fun loadNewsConversations(newsId: String?, newsRev: String?, newsConversations: String?) {
        _id = newsId ?: ""
        _rev = newsRev ?: ""
        loadingJob?.cancel()
        loadingJob = viewLifecycleOwner.lifecycleScope.launch {
            if (!isAdded) return@launch
            customProgressDialog.setText(getString(R.string.please_wait))
            customProgressDialog.show()
            try {
                val messages = sharedViewModel.parseAndBuildInitialPage(newsConversations)
                mAdapter.submitList(messages) {
                    newsConversationLoaded = true
                    handleChatRequest(sharedViewModel.chatRequest.value)
                    _binding?.recyclerGchat?.post {
                        _binding?.recyclerGchat?.scrollToPosition(mAdapter.itemCount - 1)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                customProgressDialog.dismiss()
            }
        }
    }

    private fun observeUiState() {
        val uiAndRequest = combine(sharedViewModel.chatUiState, sharedViewModel.chatRequest) { state, request -> state to request }
        collectWhenStarted(uiAndRequest) { (state, request) ->
            // aiProviders
            if (state.aiProviders != lastAiProviders) {
                lastAiProviders = state.aiProviders
                if (state.aiProviders != null) {
                    if (state.aiProviders.values.all { !it }) {
                        onFailError()
                    } else {
                        updateAIButtons(state.aiProviders)
                    }
                }
            }

            // aiProvidersLoading
            if (state.aiProvidersLoading != lastAiProvidersLoading) {
                lastAiProvidersLoading = state.aiProvidersLoading
                if (state.aiProvidersLoading) {
                    customProgressDialog.setText("${context?.getString(R.string.fetching_ai_providers)}")
                    customProgressDialog.show()
                } else {
                    customProgressDialog.dismiss()
                }
            }

            // aiProvidersError
            if (state.aiProvidersError != lastAiProvidersError) {
                lastAiProvidersError = state.aiProvidersError
                if (state.aiProvidersError && state.aiProviders == null) {
                    val cachedProviders = getCachedProviderAvailability()
                    if (cachedProviders != null) {
                        updateAIButtons(cachedProviders)
                    } else {
                        onFailError()
                    }
                }
            }

            if (newsId == null) {
                // selectedChatHistory
                if (state.selectedChatHistory != lastChatHistory) {
                    lastChatHistory = state.selectedChatHistory
                    mAdapter.clearData()
                    sharedViewModel.clearPaginationState()
                    if (hasRenderedHistory) {
                        binding.editGchatMessage.text.clear()
                    }
                    hasRenderedHistory = true
                    binding.textGchatIndicator.visibility = View.GONE
                    pendingQueryShown = false
                    if (!state.selectedChatHistory.isNullOrEmpty()) {
                        val history = sharedViewModel.processChatHistory(state.selectedChatHistory)
                        val messages = if (request is ChatRequestState.Sending) {
                            pendingQueryShown = true
                            history + ChatMessage(request.query, ChatMessage.QUERY)
                        } else {
                            history
                        }
                        mAdapter.submitList(messages) {
                            binding.recyclerGchat.post {
                                binding.recyclerGchat.scrollToPosition(mAdapter.itemCount - 1)
                            }
                        }
                    }
                }

                // selectedAiProvider
                if (state.selectedAiProvider != lastAiProvider) {
                    lastAiProvider = state.selectedAiProvider
                    aiName = state.selectedAiProvider ?: aiName
                    updateSelectedAiProvider(state.selectedAiProvider)
                }

                // selectedId and selectedRev
                if (state.selectedId != _id) {
                    _id = state.selectedId
                }
                if (state.selectedRev != _rev) {
                    _rev = state.selectedRev
                }
            }
            handleChatRequest(request)
        }
    }

    private fun isConversationLoaded() = newsId == null || newsConversationLoaded

    private fun handleChatRequest(request: ChatRequestState) {
        if (_binding == null) return
        when (request) {
            is ChatRequestState.Idle -> Unit
            is ChatRequestState.Sending -> {
                disableUI()
                if (!pendingQueryShown && isConversationLoaded()) {
                    mAdapter.addQuery(request.query)
                    pendingQueryShown = true
                }
                if (pendingQueryShown && request.reply.isNotEmpty()) {
                    mAdapter.showStreamingReply(request.reply)
                }
            }
            is ChatRequestState.Done -> {
                if (request.requestId == handledRequestId || !isConversationLoaded()) return
                handledRequestId = request.requestId
                if (pendingQueryShown) {
                    handleChatResult(request.result, request.query)
                } else {
                    handleChatResultAfterRecreate(request.result, request.query)
                }
                pendingQueryShown = false
                sharedViewModel.consumeChatResult(request.requestId)
            }
        }
    }

    fun checkAiProviders() {
        sharedViewModel.fetchAiProviders(serverUrl, getCachedProviderAvailability())
    }

    private fun updateAIButtons(aiProvidersResponse: Map<String, Boolean>) {
        if (!isAdded || context == null) return

        val aiTableRow = binding.aiTableRow
        aiTableRow.removeAllViews()

        val currentContext = requireContext()
        val modelsMap = getModelsMap()

        val providersMap = aiProvidersResponse.filter { it.value }

        if (providersMap.isEmpty()) return

        providersMap.keys.forEach { providerName ->
            val modelName = modelsMap[providerName.lowercase()] ?: "default-model"

            aiTableRow.addView(createProviderButton(currentContext, providerName, modelName))

        }

        val current = aiTableRow.children.filterIsInstance<Button>()
            .firstOrNull { aiName.isNotEmpty() && it.text.toString().equals(aiName, ignoreCase = true) }
        if (current != null) {
            updateButtonStyles(current, aiTableRow, currentContext)
        } else {
            aiTableRow.getChildAt(0)?.performClick()
        }
        isAiUnavailable = false
        refreshInputState()
        aiTableRow.post { matchProviderButtonTextSizes(aiTableRow) }
    }

    private fun matchProviderButtonTextSizes(aiTableRow: LinearLayout) {
        val buttons = aiTableRow.children.filterIsInstance<Button>().toList()
        val smallest = buttons.minOfOrNull { it.textSize } ?: return
        buttons.forEach {
            it.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)
            it.setTextSize(TypedValue.COMPLEX_UNIT_PX, smallest)
        }
    }

    private fun createProviderButton(context: Context, providerName: String, modelName: String): Button =
        Button(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(6, 0, 6, 0)
            }
            text = providerName.lowercase(Locale.getDefault())
            setTextColor(ContextCompat.getColor(context, R.color.md_black_1000))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setAutoSizeTextTypeUniformWithConfiguration(12, 18, 1, TypedValue.COMPLEX_UNIT_SP)
            setTypeface(null, Typeface.BOLD)
            setPadding(16, 8, 16, 8)
            isAllCaps = false
            setBackgroundColor(ContextCompat.getColor(context, R.color.disable_color))
            setOnClickListener { selectAI(this, providerName, modelName) }
        }

    private fun updateSelectedAiProvider(selectedAiProvider: String?) {
        if (binding.aiTableRow.isNotEmpty()) {
            for (i in 0 until binding.aiTableRow.childCount) {
                val view = binding.aiTableRow.getChildAt(i)
                if (view is Button && view.text.toString().equals(selectedAiProvider, ignoreCase = true)) {
                    val modelName = getModelsMap()[selectedAiProvider?.lowercase()] ?: "default-model"
                    selectAI(view, "$selectedAiProvider", modelName)
                    break
                }
            }
        }
    }

    private fun selectAI(selectedButton: Button, providerName: String, modelName: String) {
        val aiTableRow = binding.aiTableRow
        val context = requireContext()

        if (aiName != providerName && aiName.isNotEmpty()) {
            clearConversation()
        }

        currentID = ""
        mAdapter.lastAnimatedPosition = -1
        mAdapter.animatedMessages.clear()

        updateButtonStyles(selectedButton, aiTableRow, context)

        aiName = providerName
        aiModel = modelName

        binding.textGchatIndicator.visibility = View.GONE
    }

    private fun updateButtonStyles(selectedButton: Button, aiTableRow: LinearLayout, context: Context) {
        for (i in 0 until aiTableRow.childCount) {
            val view = aiTableRow.getChildAt(i)
            if (view is Button) {
                if (view == selectedButton) {
                    view.setBackgroundColor(ContextCompat.getColor(context, R.color.mainColor))
                    view.setTextColor(ContextCompat.getColor(context, R.color.textColorPrimary))
                } else {
                    view.setBackgroundColor(ContextCompat.getColor(context, R.color.disable_color))
                    view.setTextColor(ContextCompat.getColor(context, R.color.md_black_1000))
                }
            }
        }
    }

    private fun clearConversation() {
        mAdapter.clearData()
        sharedViewModel.clearPaginationState()
        _id = ""
        _rev = ""
        currentID = ""
        lastChatHistory = emptyList()
        sharedViewModel.setSelectedChatHistory(emptyList())
        sharedViewModel.setSelectedId("")
        sharedViewModel.setSelectedRev("")
        binding.editGchatMessage.text.clear()
        binding.textGchatIndicator.visibility = View.GONE
    }

    private fun onFailError() {
        isAiUnavailable = true
        binding.textGchatIndicator.visibility = View.VISIBLE
        binding.textGchatIndicator.text = context?.getString(R.string.virtual_assistant_currently_not_available)
        refreshInputState()
    }

    private fun startChatRequest(message: String, aiProvider: AiProvider, conversationId: String, rev: String, refreshRev: Boolean) {
        val context = if (conversationId.isEmpty() && hasCourseContext && !contextIncluded) {
            contextIncluded = true
            buildCourseContext()
        } else {
            null
        }
        val mapping = processServerUrl()
        val mapper = serverUrlMapper
        val preferences = sharedPrefManager.rawPreferences
        disableUI()

        sharedViewModel.sendChat(message, context, user?.name, aiProvider, conversationId, rev, refreshRev) {
            mapper.updateServerIfNecessary(mapping, preferences) { url -> isServerReachable(url) }
        }
    }

    private fun disableUI() {
        _binding?.let { binding ->
            binding.buttonGchatSend.isEnabled = false
            binding.editGchatMessage.isEnabled = false
            binding.imageGchatLoading.visibility = View.VISIBLE
        } ?: return
    }

    private fun enableUI() {
        _binding?.let { binding ->
            binding.imageGchatLoading.visibility = View.INVISIBLE
            refreshInputState()
        } ?: return
    }

    private fun refreshInputState() {
        _binding?.let { binding ->
            val enableInput = isUserLoaded && !isAiUnavailable &&
                sharedViewModel.chatRequest.value !is ChatRequestState.Sending
            binding.buttonGchatSend.isEnabled = enableInput
            binding.editGchatMessage.isEnabled = enableInput
        }
    }

    private fun processServerUrl(): ServerUrlMapper.UrlMapping =
        serverUrlMapper.processUrl(serverUrl)

    private fun getModelsMap(): Map<String, String> {
        val modelsString = sharedPrefManager.getRawString("ai_models")
        if (modelsString == cachedRawModelsString && cachedModelsMap != null) {
            return cachedModelsMap!!
        }
        val parsedMap: Map<String, String> = if (modelsString.isNotEmpty()) {
            GsonUtils.gson.fromJson(modelsString, object : TypeToken<Map<String, String>>() {}.type) ?: emptyMap()
        } else {
            emptyMap()
        }
        cachedRawModelsString = modelsString
        cachedModelsMap = parsedMap
        return parsedMap
    }

    private fun getCachedProviderAvailability(): Map<String, Boolean>? {
        val modelsMap = getModelsMap()
        if (modelsMap.isEmpty()) return null
        return modelsMap.keys
            .mapNotNull { key -> key.takeIf { it.isNotBlank() } }
            .distinct()
            .associateWith { true }
            .takeIf { it.isNotEmpty() }
    }

    private fun handleChatResult(result: ChatResult, query: String) {
        when (result) {
            is ChatResult.Success -> {
                if (!mAdapter.finishStreamingReply(result.response)) {
                    mAdapter.addResponse(result.response, ChatMessage.RESPONSE_SOURCE_NETWORK)
                }
                _rev = result.rev
                currentID = result.id
                keepConversationInViewModel(result, query)
                if (isAdded && activity is DashboardActivity) {
                    (activity as DashboardActivity).refreshChatHistory()
                }
            }
            is ChatResult.Error -> {
                mAdapter.dropStreamingReply()
                restoreUnsentQuery(query)
                showError(result.message)
            }
        }
        enableUI()
    }

    private fun handleChatResultAfterRecreate(result: ChatResult, query: String) {
        when (result) {
            is ChatResult.Success -> {
                val messages = mAdapter.currentList +
                    ChatMessage(query, ChatMessage.QUERY) +
                    ChatMessage(result.response, ChatMessage.RESPONSE, ChatMessage.RESPONSE_SOURCE_NETWORK)
                mAdapter.submitList(messages) {
                    _binding?.recyclerGchat?.scrollToPosition(mAdapter.itemCount - 1)
                }
                _rev = result.rev
                currentID = result.id
                keepConversationInViewModel(result, query)
                if (isAdded && activity is DashboardActivity) {
                    (activity as DashboardActivity).refreshChatHistory()
                }
            }
            is ChatResult.Error -> {
                restoreUnsentQuery(query)
                showError(result.message)
            }
        }
        enableUI()
    }

    private suspend fun restoreCourseStepChat() {
        val userName = user?.name ?: return
        val step = stepId?.takeIf { hasCourseContext && it.isNotBlank() } ?: return
        val chatId = sharedPrefManager.getCourseStepChatId(userName, step) ?: return
        if (sharedViewModel.restoreChat(chatId, userName, hideCourseContext = true)) {
            contextIncluded = true
        }
    }

    private fun rememberCourseStepChat(chatId: String) {
        val userName = user?.name ?: return
        val step = stepId?.takeIf { hasCourseContext && it.isNotBlank() } ?: return
        if (chatId.isNotBlank()) sharedPrefManager.setCourseStepChatId(userName, step, chatId)
    }

    private fun keepConversationInViewModel(result: ChatResult.Success, query: String) {
        rememberCourseStepChat(result.id)
        val turn = Conversation().apply {
            this.query = query
            response = result.response
        }
        val history = sharedViewModel.selectedChatHistory.value.orEmpty() + turn
        lastChatHistory = history
        sharedViewModel.setSelectedChatHistory(history)
        sharedViewModel.setSelectedId(result.id)
        sharedViewModel.setSelectedRev(result.rev)
    }

    private fun restoreUnsentQuery(query: String) {
        _binding?.editGchatMessage?.let { input ->
            if (input.text.isNullOrEmpty()) {
                input.setText(query)
                input.setSelection(query.length)
            }
        }
    }

    private fun showError(message: String?) {
        _binding?.let { binding ->
            binding.textGchatIndicator.visibility = View.VISIBLE
            binding.textGchatIndicator.text = message?.takeIf { it.isNotBlank() }
                ?: getString(R.string.request_failed_please_retry)
        }
    }

    private fun loadMoreConversations() {
        val (newMessages, hasLoadMoreAbove) = sharedViewModel.loadMoreConversations()
        mAdapter.prependMessages(newMessages, hasLoadMoreAbove = hasLoadMoreAbove)
    }

    private fun clearChatDetail() {
        if (sharedViewModel.chatRequest.value !is ChatRequestState.Idle) return
        if (newsId == null && sharedViewModel.selectedChatHistory.value.isNullOrEmpty()) {
            if (::mAdapter.isInitialized) {
                mAdapter.clearData()
                _id = ""
                _rev = ""
            }
        }
    }

    override fun onDestroyView() {
        if (this::messageTextWatcher.isInitialized) {
            binding.editGchatMessage.removeTextChangedListener(messageTextWatcher)
        }
        clearAlternativeUrlIfPrimaryRestored()
        loadingJob?.cancel()
        speechRecognizer?.destroy()

        lastChatHistory = null
        hasRenderedHistory = false
        lastAiProvider = null
        lastAiProvidersLoading = null
        lastAiProvidersError = null
        lastAiProviders = null

        cachedRawModelsString = null
        cachedModelsMap = null

        super.onDestroyView()
    }

    private fun clearAlternativeUrlIfPrimaryRestored() {
        if (!sharedPrefManager.isAlternativeUrl()) return
        val primaryUrl = serverUrl
        val prefManager = sharedPrefManager
        MainApplication.applicationScope.launch(dispatcherProvider.io) {
            if (isPrimaryServerReachable(primaryUrl)) {
                prefManager.setAlternativeUrl("")
                prefManager.setProcessedAlternativeUrl("")
                prefManager.setIsAlternativeUrl(false)
            }
        }
    }

    private fun buildCourseContext(): String {
        val sb = StringBuilder()
        if (!courseTitle.isNullOrBlank()) sb.append("Course \"$courseTitle\"")
        if (stepNumber > 0) sb.append(", Step $stepNumber")
        if (!stepTitle.isNullOrBlank()) sb.append(": \"$stepTitle\"")
        val text = selectedText
        val desc = stepDescription
        if (!text.isNullOrBlank()) {
            val passage = text.take(300)
            sb.append(". Highlighted passage: \"$passage${if (text.length > 300) "..." else ""}\"")
        } else if (!desc.isNullOrBlank()) {
            val truncated = desc.take(400)
            sb.append(". Content: $truncated${if (desc.length > 400) "..." else ""}")
        }
        return sb.toString()
    }

    private fun buildBannerText(): String {
        val title = stepTitle
        val label = when {
            stepNumber > 0 && !title.isNullOrBlank() -> "Step $stepNumber: $title"
            !title.isNullOrBlank() -> title
            else -> courseTitle ?: ""
        }
        return getString(R.string.course_context_banner, label)
    }

    companion object {
        const val ARG_COURSE_TITLE = "course_title"
        const val ARG_STEP_TITLE = "step_title"
        const val ARG_STEP_DESCRIPTION = "step_description"
        const val ARG_STEP_NUMBER = "step_number"
        const val ARG_STEP_ID = "step_id"
        const val ARG_SELECTED_TEXT = "selected_text"
    }
}

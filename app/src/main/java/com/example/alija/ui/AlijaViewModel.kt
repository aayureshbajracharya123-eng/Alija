package com.example.alija.ui

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.alija.ai.AlijaAiService
import com.example.alija.ai.AlijaStreamEvent
import com.example.alija.data.AlijaFirestoreRepository
import com.example.alija.data.ChatMessage
import com.example.alija.data.Conversation
import com.example.alija.data.PreferredLanguage
import com.example.alija.data.ResponseStyle
import com.example.alija.data.UserPreferences
import com.example.alija.data.WebSource
import com.example.alija.util.AttachmentHelper
import com.example.alija.util.StagedAttachment
import com.example.alija.voice.VoiceController
import com.example.alija.voice.VoiceUiState
import com.example.alija.web.WebSearchService
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "AlijaViewModel"
private const val STOP_TIMEOUT_MS = 5_000L

sealed interface GenerationPhase {
    data object Idle : GenerationPhase
    data object SearchingWeb : GenerationPhase
    data object Thinking : GenerationPhase
    data class Streaming(val text: String, val modelUsed: String, val sources: List<WebSource>) : GenerationPhase
}

data class AlijaUiState(
    val activeConversationId: String? = null,
    val draftText: String = "",
    val stagedAttachment: StagedAttachment? = null,
    val isLoadingAttachment: Boolean = false,
    val generationPhase: GenerationPhase = GenerationPhase.Idle,
    val webSearchEnabled: Boolean = true,
    val searchQuery: String = "",
    val errorBanner: String? = null,
    val infoBanner: String? = null,
    val showSettingsSheet: Boolean = false,
    val conversationToRename: Conversation? = null,
    val conversationToDelete: Conversation? = null,
    val isReadyForNewChat: Boolean = true
)

sealed interface ListUiState<out T> {
    data object Loading : ListUiState<Nothing>
    data class Success<T>(val data: T) : ListUiState<T>
    data class Error(val message: String) : ListUiState<Nothing>
}

class AlijaViewModel(
    private val repository: AlijaFirestoreRepository,
    private val aiService: AlijaAiService,
    private val webSearchService: WebSearchService,
    private val voiceController: VoiceController,
    private val currentUserId: String
) : ViewModel() {

    private val _uiState = MutableStateFlow(AlijaUiState())
    val uiState: StateFlow<AlijaUiState> = _uiState.asStateFlow()

    val voiceState: StateFlow<VoiceUiState> = voiceController.state

    private val activeConversationIdFlow = MutableStateFlow<String?>(null)
    private var generationJob: Job? = null

    val preferences: StateFlow<UserPreferences> = repository.observePreferences(currentUserId)
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            Log.w(TAG, "Error observing preferences", firestoreError ?: error)
            emit(UserPreferences(userId = currentUserId))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = UserPreferences(userId = currentUserId)
        )

    val conversationsState: StateFlow<ListUiState<List<Conversation>>> =
        repository.observeConversations(currentUserId)
            .map<List<Conversation>, ListUiState<List<Conversation>>> { ListUiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val root = firestoreError ?: error
                Log.w(TAG, "Error observing conversations", root)
                emit(ListUiState.Error(root.message ?: "Failed to load conversations."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = ListUiState.Loading
            )

    @Suppress("OPT_IN_USAGE")
    val messagesState: StateFlow<ListUiState<List<ChatMessage>>> = activeConversationIdFlow
        .flatMapLatest { convId ->
            if (convId.isNullOrBlank()) {
                flowOf<ListUiState<List<ChatMessage>>>(ListUiState.Success(emptyList()))
            } else {
                repository.observeMessages(currentUserId, convId)
                    .map<List<ChatMessage>, ListUiState<List<ChatMessage>>> { ListUiState.Success(it) }
                    .catch { error ->
                        val firestoreError = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (firestoreError == null && error is CancellationException) throw error
                        val root = firestoreError ?: error
                        Log.w(TAG, "Error observing messages", root)
                        emit(ListUiState.Error(root.message ?: "Failed to load messages."))
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = ListUiState.Success(emptyList())
        )

    fun updateDraft(text: String) {
        _uiState.update { it.copy(draftText = text) }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun toggleWebSearch() {
        _uiState.update { it.copy(webSearchEnabled = !it.webSearchEnabled) }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorBanner = null) }
    }

    fun dismissInfo() {
        _uiState.update { it.copy(infoBanner = null) }
    }

    fun setShowSettingsSheet(show: Boolean) {
        _uiState.update { it.copy(showSettingsSheet = show) }
    }

    fun requestRenameConversation(conversation: Conversation?) {
        _uiState.update { it.copy(conversationToRename = conversation) }
    }

    fun requestDeleteConversation(conversation: Conversation?) {
        _uiState.update { it.copy(conversationToDelete = conversation) }
    }

    fun startNewChat() {
        stopGeneration()
        voiceController.stopSpeaking()
        activeConversationIdFlow.value = null
        _uiState.update {
            it.copy(
                activeConversationId = null,
                draftText = "",
                stagedAttachment = null,
                generationPhase = GenerationPhase.Idle,
                errorBanner = null,
                isReadyForNewChat = true
            )
        }
    }

    fun selectConversation(conversationId: String) {
        stopGeneration()
        voiceController.stopSpeaking()
        activeConversationIdFlow.value = conversationId
        _uiState.update {
            it.copy(
                activeConversationId = conversationId,
                generationPhase = GenerationPhase.Idle,
                errorBanner = null,
                isReadyForNewChat = false
            )
        }
    }

    fun attachImage(context: Context, uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingAttachment = true, errorBanner = null) }
            val result = AttachmentHelper.loadResizedBitmap(context, uri)
            result.onSuccess { imageAttachment ->
                _uiState.update {
                    it.copy(
                        stagedAttachment = imageAttachment,
                        isLoadingAttachment = false
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingAttachment = false,
                        errorBanner = err.message ?: "Could not load selected image."
                    )
                }
            }
        }
    }

    fun attachDocument(context: Context, uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingAttachment = true, errorBanner = null) }
            val result = AttachmentHelper.loadDocumentText(context, uri)
            result.onSuccess { docAttachment ->
                _uiState.update {
                    it.copy(
                        stagedAttachment = docAttachment,
                        isLoadingAttachment = false
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingAttachment = false,
                        errorBanner = err.message ?: "Could not read selected file."
                    )
                }
            }
        }
    }

    fun clearAttachment() {
        _uiState.update { it.copy(stagedAttachment = null) }
    }

    fun sendStarterPrompt(prompt: String) {
        _uiState.update { it.copy(draftText = prompt) }
        sendMessage()
    }

    fun sendMessage(overridePrompt: String? = null) {
        val currentState = _uiState.value
        if (currentState.generationPhase != GenerationPhase.Idle) return

        val rawPrompt = (overridePrompt ?: currentState.draftText).trim()
        val attachment = currentState.stagedAttachment
        if (rawPrompt.isEmpty() && attachment == null) return

        val displayPrompt = rawPrompt.ifBlank {
            when (attachment) {
                is StagedAttachment.ImageAttachment -> "Analyze this photo"
                is StagedAttachment.DocumentAttachment -> {
                    if (attachment.isSpreadsheet) "Analyze ${attachment.label}: key insights, totals, and trends"
                    else "Summarize ${attachment.label}"
                }
                null -> ""
            }
        }

        val currentMessages = (messagesState.value as? ListUiState.Success)?.data.orEmpty()
        val prefs = preferences.value
        val language = PreferredLanguage.fromCode(prefs.preferredLanguage)
        val style = ResponseStyle.fromCode(prefs.responseStyle)

        // Clear composer immediately for snappy Gemini-like feel
        if (overridePrompt == null) {
            _uiState.update {
                it.copy(
                    draftText = "",
                    stagedAttachment = null,
                    errorBanner = null,
                    generationPhase = GenerationPhase.Thinking
                )
            }
        } else {
            _uiState.update {
                it.copy(errorBanner = null, generationPhase = GenerationPhase.Thinking)
            }
        }

        generationJob = viewModelScope.launch {
            try {
                // Ensure conversation exists
                var convId = _uiState.value.activeConversationId
                val isFirstTurn = convId.isNullOrBlank() || currentMessages.isEmpty()
                val autoTitle = displayPrompt.replace(Regex("\\s+"), " ").take(48)

                if (convId.isNullOrBlank()) {
                    val createResult = repository.createConversation(
                        title = autoTitle,
                        language = language
                    )
                    convId = createResult.getOrElse { err ->
                        _uiState.update {
                            it.copy(
                                generationPhase = GenerationPhase.Idle,
                                errorBanner = err.message ?: "Failed to create conversation."
                            )
                        }
                        return@launch
                    }
                    activeConversationIdFlow.value = convId
                    _uiState.update {
                        it.copy(activeConversationId = convId, isReadyForNewChat = false)
                    }
                }

                // Persist user message immediately (unless regenerating an existing prompt)
                if (overridePrompt == null) {
                    val attachmentLabel = attachment?.label
                    val attachmentType = when (attachment) {
                        is StagedAttachment.ImageAttachment -> "image"
                        is StagedAttachment.DocumentAttachment -> "document"
                        null -> null
                    }
                    val saveUserRes = repository.addMessage(
                        conversationId = convId,
                        role = "user",
                        content = displayPrompt,
                        hasAttachment = attachment != null,
                        attachmentLabel = attachmentLabel,
                        attachmentType = attachmentType,
                        newTitleIfFirst = if (isFirstTurn) autoTitle else null
                    )
                    if (saveUserRes.isFailure) {
                        _uiState.update {
                            it.copy(
                                generationPhase = GenerationPhase.Idle,
                                errorBanner = saveUserRes.exceptionOrNull()?.message
                                    ?: "Could not save your message."
                            )
                        }
                        return@launch
                    }
                }

                // Optional live web search (ported from ALIJA Python app)
                var webSources: List<WebSource> = emptyList()
                var webContext: String? = null
                if (_uiState.value.webSearchEnabled && webSearchService.shouldSearchWeb(displayPrompt)) {
                    _uiState.update { it.copy(generationPhase = GenerationPhase.SearchingWeb) }
                    val result = webSearchService.search(displayPrompt)
                    webSources = result.sources
                    webContext = result.contextText
                }

                _uiState.update { it.copy(generationPhase = GenerationPhase.Thinking) }

                val imageBitmap = (attachment as? StagedAttachment.ImageAttachment)?.bitmap
                val docAttachment = attachment as? StagedAttachment.DocumentAttachment

                var finalReply = ""
                var finalModel = "gemini-4-hydrogen"

                aiService.streamReply(
                    historyMessages = if (overridePrompt == null) currentMessages else currentMessages.dropLast(1),
                    userPrompt = displayPrompt,
                    imageBitmap = imageBitmap,
                    documentName = docAttachment?.label,
                    documentContent = docAttachment?.content,
                    isSpreadsheet = docAttachment?.isSpreadsheet == true,
                    webContext = webContext,
                    language = language,
                    style = style
                ).collect { event ->
                    when (event) {
                        is AlijaStreamEvent.Chunk -> {
                            _uiState.update {
                                it.copy(
                                    generationPhase = GenerationPhase.Streaming(
                                        text = event.accumulatedText,
                                        modelUsed = event.modelUsed,
                                        sources = webSources
                                    )
                                )
                            }
                        }
                        is AlijaStreamEvent.Complete -> {
                            finalReply = event.fullText
                            finalModel = event.modelUsed
                        }
                    }
                }

                if (finalReply.isBlank()) {
                    _uiState.update {
                        it.copy(
                            generationPhase = GenerationPhase.Idle,
                            errorBanner = "Alija returned an empty response. Please try again."
                        )
                    }
                    return@launch
                }

                val saveAssistantRes = repository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = finalReply,
                    sources = webSources,
                    modelUsed = finalModel
                )

                val savedMsgId = saveAssistantRes.getOrNull() ?: "latest"
                _uiState.update { it.copy(generationPhase = GenerationPhase.Idle) }

                if (saveAssistantRes.isFailure) {
                    _uiState.update {
                        it.copy(errorBanner = "Reply received, but failed to save to cloud history.")
                    }
                }

                if (prefs.autoSpeak) {
                    voiceController.speak(savedMsgId, finalReply, language)
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI generation timed out", e)
                _uiState.update {
                    it.copy(
                        generationPhase = GenerationPhase.Idle,
                        errorBanner = "The request timed out. Please check your connection and try again."
                    )
                }
            } catch (e: CancellationException) {
                _uiState.update { it.copy(generationPhase = GenerationPhase.Idle) }
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI generation failed", e)
                _uiState.update {
                    it.copy(
                        generationPhase = GenerationPhase.Idle,
                        errorBanner = e.localizedMessage ?: "Alija couldn't respond right now. Please try again."
                    )
                }
            }
        }
    }

    fun regenerateLastReply() {
        val currentMessages = (messagesState.value as? ListUiState.Success)?.data ?: return
        val lastUserMessage = currentMessages.lastOrNull { it.role == "user" } ?: return
        sendMessage(overridePrompt = lastUserMessage.content)
    }

    fun stopGeneration() {
        val partial = (_uiState.value.generationPhase as? GenerationPhase.Streaming)
        generationJob?.cancel()
        generationJob = null
        val convId = _uiState.value.activeConversationId
        if (partial != null && partial.text.isNotBlank() && !convId.isNullOrBlank()) {
            viewModelScope.launch {
                repository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = partial.text,
                    sources = partial.sources,
                    modelUsed = partial.modelUsed
                )
            }
        }
        _uiState.update { it.copy(generationPhase = GenerationPhase.Idle) }
    }

    fun startVoiceInput() {
        val language = PreferredLanguage.fromCode(preferences.value.preferredLanguage)
        voiceController.startListening(
            language = language,
            onFinalResult = { recognized ->
                _uiState.update { it.copy(draftText = recognized) }
                sendMessage()
            },
            onError = { message ->
                _uiState.update { it.copy(errorBanner = message) }
            }
        )
    }

    fun stopVoiceInput() {
        voiceController.stopListening()
    }

    fun toggleSpeakMessage(messageId: String, content: String) {
        val language = PreferredLanguage.fromCode(preferences.value.preferredLanguage)
        voiceController.speak(messageId, content, language)
    }

    fun stopSpeaking() {
        voiceController.stopSpeaking()
    }

    fun updateLanguage(language: PreferredLanguage) {
        val current = preferences.value
        viewModelScope.launch {
            val res = repository.savePreferences(
                preferredLanguage = language,
                autoSpeak = current.autoSpeak,
                responseStyle = ResponseStyle.fromCode(current.responseStyle)
            )
            res.onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message ?: "Failed to save language preference.") }
            }
        }
    }

    fun updateAutoSpeak(enabled: Boolean) {
        val current = preferences.value
        if (!enabled) voiceController.stopSpeaking()
        viewModelScope.launch {
            val res = repository.savePreferences(
                preferredLanguage = PreferredLanguage.fromCode(current.preferredLanguage),
                autoSpeak = enabled,
                responseStyle = ResponseStyle.fromCode(current.responseStyle)
            )
            res.onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message ?: "Failed to update setting.") }
            }
        }
    }

    fun updateResponseStyle(style: ResponseStyle) {
        val current = preferences.value
        viewModelScope.launch {
            val res = repository.savePreferences(
                preferredLanguage = PreferredLanguage.fromCode(current.preferredLanguage),
                autoSpeak = current.autoSpeak,
                responseStyle = style
            )
            res.onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message ?: "Failed to save response style.") }
            }
        }
    }

    fun confirmRenameConversation(conversation: Conversation, newTitle: String) {
        _uiState.update { it.copy(conversationToRename = null) }
        val clean = newTitle.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            repository.renameConversation(conversation.id, clean).onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message ?: "Could not rename chat.") }
            }
        }
    }

    fun togglePinConversation(conversation: Conversation) {
        viewModelScope.launch {
            repository.togglePinConversation(conversation.id, !conversation.pinned).onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message ?: "Could not update chat.") }
            }
        }
    }

    fun confirmDeleteConversation(conversation: Conversation) {
        _uiState.update { it.copy(conversationToDelete = null) }
        viewModelScope.launch {
            val deletingActive = _uiState.value.activeConversationId == conversation.id
            repository.deleteConversation(conversation.id).onSuccess {
                if (deletingActive) {
                    startNewChat()
                }
                _uiState.update { it.copy(infoBanner = "Conversation deleted.") }
            }.onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message ?: "Could not delete chat.") }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        generationJob?.cancel()
        voiceController.release()
    }
}

package com.example.localai

import android.app.Application
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatMessage(
    val id: Long = System.nanoTime(),
    val isUser: Boolean,
    val text: String,
    val stats: String = ""
)

data class ChatUiState(
    val modelName: String? = null,
    val modelSize: String? = null,
    val isModelLoaded: Boolean = false,
    val isLoadingModel: Boolean = false,
    val isGenerating: Boolean = false,
    val errorMessage: String? = null,
    val messages: List<ChatMessage> = emptyList(),
    val threads: Int = 4,
    val maxTokens: Int = 512,
    val temperature: Float = 0.7f,
    val systemPrompt: String = "أنت مساعد ذكاء اصطناعي ذكي ومفيد، تجيب بوضوح ودقة."
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var activePfd: ParcelFileDescriptor? = null
    private var generationJob: Job? = null

    init {
        val lastUri = ModelStorageHelper.getLastModelUri(application)
        if (lastUri != null) {
            loadModelFromUri(lastUri, persist = false)
        }
    }

    fun loadModelFromUri(uri: Uri, persist: Boolean = true) {
        if (_uiState.value.isLoadingModel || _uiState.value.isGenerating) return

        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isLoadingModel = true, errorMessage = null) }

            val context = getApplication<Application>()
            val opened = ModelStorageHelper.openModelDescriptor(context, uri)
            if (opened?.diagnosticError != null) {
                _uiState.update {
                    it.copy(
                        isLoadingModel = false,
                        errorMessage = opened.diagnosticError
                    )
                }
                return@launch
            }
            if (opened == null) {
                _uiState.update {
                    it.copy(
                        isLoadingModel = false,
                        errorMessage = "تعذر فتح ملف النموذج. تأكد من صلاحية الوصول للملف."
                    )
                }
                return@launch
            }

            NativeEngine.unloadModel()
            runCatching { activePfd?.close() }
            activePfd = opened.pfd

            val ok = NativeEngine.loadModel(opened.nativePath, _uiState.value.threads)
            if (ok) {
                if (persist) ModelStorageHelper.saveLastModelUri(context, uri)
                _uiState.update {
                    it.copy(
                        modelName = opened.displayName,
                        modelSize = opened.sizeFormatted,
                        isModelLoaded = true,
                        isLoadingModel = false,
                        errorMessage = null
                    )
                }
            } else {
                runCatching { activePfd?.close() }
                activePfd = null
                _uiState.update {
                    it.copy(
                        isModelLoaded = false,
                        isLoadingModel = false,
                        errorMessage = "فشل تحميل النموذج: " + NativeEngine.getLastError()
                    )
                }
            }
        }
    }

    fun unloadCurrentModel() {
        if (_uiState.value.isGenerating) stopGeneration()
        viewModelScope.launch(Dispatchers.IO) {
            NativeEngine.unloadModel()
            runCatching { activePfd?.close() }
            activePfd = null
            ModelStorageHelper.clearLastModelUri(getApplication())
            _uiState.update {
                it.copy(modelName = null, modelSize = null, isModelLoaded = false, errorMessage = null)
            }
        }
    }

    fun sendMessage(userText: String) {
        val trimmed = userText.trim()
        if (trimmed.isEmpty() || !_uiState.value.isModelLoaded || _uiState.value.isGenerating) return

        val userMsg = ChatMessage(isUser = true, text = trimmed)
        val assistantMsgId = System.nanoTime() + 1
        val placeholderMsg = ChatMessage(id = assistantMsgId, isUser = false, text = "")

        _uiState.update {
            it.copy(isGenerating = true, messages = it.messages + userMsg + placeholderMsg)
        }

        val snap = _uiState.value
        val formattedPrompt = buildChatMlPrompt(snap.systemPrompt, snap.messages.dropLast(1))

        generationJob = viewModelScope.launch(Dispatchers.IO) {
            val startTime = SystemClock.elapsedRealtime()
            var tokenCount = 0
            val sb = StringBuilder()

            val finalResult = NativeEngine.generateReplyStream(
                formattedPrompt = formattedPrompt,
                threads = snap.threads,
                maxTokens = snap.maxTokens,
                temperature = snap.temperature,
                callback = NativeEngine.TokenCallback { piece ->
                    tokenCount += 1
                    sb.append(piece)
                    val currentText = sb.toString()
                    _uiState.update { current ->
                        current.copy(
                            messages = current.messages.map { m ->
                                if (m.id == assistantMsgId) m.copy(text = currentText) else m
                            }
                        )
                    }
                }
            )

            val elapsedSec = ((SystemClock.elapsedRealtime() - startTime) / 1000.0).coerceAtLeast(0.1)
            val tps = String.format("%.1f tok/s", tokenCount / elapsedSec)
            val cleanText = finalResult.trim().ifEmpty { sb.toString().trim().ifEmpty { "(تم الإيقاف)" } }

            _uiState.update { current ->
                current.copy(
                    isGenerating = false,
                    messages = current.messages.map { m ->
                        if (m.id == assistantMsgId) m.copy(text = cleanText, stats = tps) else m
                    }
                )
            }
        }
    }

    fun stopGeneration() {
        NativeEngine.stopGeneration()
    }

    fun clearChat() {
        if (_uiState.value.isGenerating) stopGeneration()
        _uiState.update { it.copy(messages = emptyList()) }
    }

    fun updateSettings(threads: Int, maxTokens: Int, temperature: Float, systemPrompt: String) {
        _uiState.update {
            it.copy(threads = threads, maxTokens = maxTokens, temperature = temperature, systemPrompt = systemPrompt)
        }
    }

    private fun buildChatMlPrompt(systemPrompt: String, history: List<ChatMessage>): String {
        val sb = StringBuilder()
        if (systemPrompt.isNotBlank()) {
            sb.append("<|im_start|>system\n").append(systemPrompt.trim()).append("<|im_end|>\n")
        }
        for (msg in history.takeLast(8)) {
            if (msg.isUser) {
                sb.append("<|im_start|>user\n").append(msg.text).append("<|im_end|>\n")
            } else if (msg.text.isNotBlank()) {
                sb.append("<|im_start|>assistant\n").append(msg.text).append("<|im_end|>\n")
            }
        }
        sb.append("<|im_start|>assistant\n")
        return sb.toString()
    }

    override fun onCleared() {
        super.onCleared()
        NativeEngine.unloadModel()
        runCatching { activePfd?.close() }
    }
}

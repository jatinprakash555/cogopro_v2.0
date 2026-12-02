package com.cogopro.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cogopro.v2.engine.DownloadState
import com.cogopro.v2.engine.ModelDownloader
import com.cogopro.v2.engine.NativeBonsaiEngine
import com.cogopro.v2.engine.StreamEvent
import com.cogopro.v2.engine.StreamMetrics
import com.cogopro.v2.search.SearchMode
import com.cogopro.v2.search.WebSearchEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val engine = NativeBonsaiEngine(application)
    private var nextId = 1L
    private var generationJob: Job? = null
    private var downloadJob: Job? = null

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _speedText = MutableStateFlow("Rust + C++ | Ready")
    val speedText: StateFlow<String> = _speedText.asStateFlow()

    private val _attachedImagePath = MutableStateFlow<String?>(null)
    val attachedImagePath: StateFlow<String?> = _attachedImagePath.asStateFlow()

    private val _searchMode = MutableStateFlow(SearchMode.AUTO)
    val searchMode: StateFlow<SearchMode> = _searchMode.asStateFlow()

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    private val _isModelChecking = MutableStateFlow(true)
    val isModelChecking: StateFlow<Boolean> = _isModelChecking.asStateFlow()

    val isModelLoaded: StateFlow<Boolean> = engine.isLoaded
    val backendStatus: StateFlow<String> = engine.backendStatus

    init {
        viewModelScope.launch {
            _isModelChecking.value = true
            _speedText.value = "Loading Bonsai model..."
            val loaded = engine.autoLoadModel()
            _isModelChecking.value = false
            _speedText.value = if (loaded) {
                "Ready | ${engine.activeModelName}" + if (engine.hasVision) " (Vision Ready)" else ""
            } else {
                "Tap Download Model below to get started"
            }
        }
    }

    fun startModelDownload(includeVision: Boolean) {
        if (downloadJob?.isActive == true) return
        downloadJob = viewModelScope.launch {
            ModelDownloader.downloadBonsai(getApplication(), includeVision).collect { state ->
                _downloadState.value = state
                when (state) {
                    is DownloadState.Downloading -> {
                        val doneMb = state.bytesDownloaded / (1024 * 1024)
                        val totalMb = (state.totalBytes / (1024 * 1024)).coerceAtLeast(1)
                        _speedText.value = "${state.label}: $doneMb / $totalMb MB (${state.percent}%)"
                    }
                    is DownloadState.Completed -> {
                        _speedText.value = "Loading downloaded Bonsai model..."
                        val ok = engine.autoLoadModel()
                        _speedText.value = if (ok) {
                            "Ready | ${engine.activeModelName}" + if (engine.hasVision) " (Vision Ready)" else ""
                        } else {
                            "Download saved, failed to initialize"
                        }
                        _downloadState.value = DownloadState.Idle
                    }
                    is DownloadState.Error -> {
                        _speedText.value = "Download error: ${state.message}"
                    }
                    DownloadState.Idle -> Unit
                }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        _downloadState.value = DownloadState.Idle
        _speedText.value = "Download paused — tap Download to resume"
    }

    fun attachImageFromUri(uri: Uri) {
        viewModelScope.launch {
            val path = saveScaledImageToCache(uri, "attached_image.jpg", maxDim = 448)
            _attachedImagePath.value = path
        }
    }

    fun clearAttachment() {
        _attachedImagePath.value = null
    }

    fun loadModelFromUri(uri: Uri) {
        viewModelScope.launch {
            _speedText.value = "Importing GGUF model..."
            val path = copyUriToCache(uri, "bonsai_model.gguf")
            if (path != null) {
                val ok = engine.loadModel(path)
                _speedText.value = if (ok) "Model ready (${engine.activeModelName})" else "Load failed"
            } else {
                _speedText.value = "Failed to read selected file"
            }
        }
    }

    fun cycleSearchMode() {
        _searchMode.value = when (_searchMode.value) {
            SearchMode.AUTO -> SearchMode.ALWAYS
            SearchMode.ALWAYS -> SearchMode.OFF
            SearchMode.OFF -> SearchMode.AUTO
        }
    }

    fun clearChat() {
        if (_isGenerating.value) {
            stopGeneration()
        }
        _messages.value = emptyList()
        _attachedImagePath.value = null
        _speedText.value = if (engine.isLoaded.value) {
            "New session | ${engine.activeModelName}" + if (engine.hasVision) " (Vision ON)" else ""
        } else {
            "New session"
        }
    }

    fun sendMessage(rawText: String) {
        val prompt = rawText.trim()
        if (prompt.isEmpty() || _isGenerating.value) return

        val priorHistory = _messages.value
        val imgPath = _attachedImagePath.value
        _attachedImagePath.value = null

        val userMsg = ChatMessage(id = nextId++, text = prompt, isUser = true, imagePath = imgPath)
        val aiMsgId = nextId++
        val aiPlaceholder = ChatMessage(id = aiMsgId, text = "...", isUser = false)

        _messages.value = priorHistory + userMsg + aiPlaceholder
        _isGenerating.value = true

        val sb = StringBuilder()

        generationJob = viewModelScope.launch {
            val useSearch = WebSearchEngine.shouldSearch(prompt, _searchMode.value, imgPath != null)
            var searchContext: String? = null
            if (useSearch) {
                _speedText.value = "Searching web & knowledge base..."
                updateAiMessage(aiMsgId, "Searching web & knowledge base...", badge = null)
                val searchQuery = enrichFollowUpSearchQuery(prompt, priorHistory)
                val searchRes = WebSearchEngine.search(searchQuery)
                if (searchRes != null) {
                    searchContext = searchRes.contextBlock
                    _speedText.value = "${searchRes.sourceSummary} | Generating..."
                    updateAiMessage(aiMsgId, "...", badge = searchRes.sourceSummary)
                }
            }

            val formattedPrompt = buildPrompt(prompt, priorHistory, searchContext)
            var lastMetrics: StreamMetrics? = null
            var lastUiEmitMs = 0L
            var lastSpeedEmitMs = 0L
            engine.generateStream(formattedPrompt, imgPath).collect { event ->
                when (event) {
                    is StreamEvent.Token -> {
                        sb.append(event.text)
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastUiEmitMs >= 55L || sb.length <= 12) {
                            lastUiEmitMs = nowMs
                            updateAiMessage(aiMsgId, sb.toString())
                        }
                    }
                    is StreamEvent.Metrics -> {
                        val m = event.metrics
                        lastMetrics = m
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastSpeedEmitMs >= 200L) {
                            lastSpeedEmitMs = nowMs
                            _speedText.value = "⚡ ${m.tokensPerSecond} tok/s | TTFT: ${m.ttftMs}ms | ${m.tokenCount} tok"
                        }
                    }
                    is StreamEvent.Error -> {
                        updateAiMessage(aiMsgId, event.message, meta = "Status: ERROR")
                    }
                    is StreamEvent.Done -> {
                        val m = lastMetrics
                        if (m != null) {
                            _speedText.value = "⚡ ${m.tokensPerSecond} tok/s | TTFT: ${m.ttftMs}ms | ${m.tokenCount} tok"
                        }
                        val finalText = sb.toString().ifBlank { "(Empty response)" }
                        val eosLabel = if (event.stopReason == "EOG") "EOS (EOG)" else "Stop: ${event.stopReason}"
                        val meta = if (m != null) {
                            "${m.tokenCount} tok • ${m.tokensPerSecond} tok/s • TTFT ${m.ttftMs}ms • $eosLabel"
                        } else {
                            eosLabel
                        }
                        updateAiMessage(aiMsgId, finalText, meta = meta)
                    }
                }
            }
            _isGenerating.value = false
        }
    }

    fun stopGeneration() {
        engine.stop()
    }

    private fun updateAiMessage(
        id: Long,
        text: String,
        badge: String? = null,
        meta: String? = null
    ) {
        val list = _messages.value.toMutableList()
        val idx = list.indexOfLast { it.id == id }
        if (idx >= 0) {
            list[idx] = list[idx].copy(
                text = text,
                badgeText = badge ?: list[idx].badgeText,
                metaText = meta ?: list[idx].metaText
            )
            _messages.value = list
        }
    }

    private fun enrichFollowUpSearchQuery(prompt: String, priorHistory: List<ChatMessage>): String {
        val followUpRef = Regex("\\b(it|its|there|that|this|those|them|same|tomorrow|tonight|more|details)\\b", RegexOption.IGNORE_CASE)
        if (prompt.length < 55 && followUpRef.containsMatchIn(prompt)) {
            val lastUser = priorHistory.lastOrNull { it.isUser }?.text
            if (!lastUser.isNullOrBlank()) {
                return "$prompt ${lastUser.take(80)}"
            }
        }
        return prompt
    }

    private fun buildPrompt(
        userPrompt: String,
        priorHistory: List<ChatMessage>,
        searchContext: String?
    ): String {
        val nowStr = ZonedDateTime.now().format(
            DateTimeFormatter.ofPattern("EEEE, yyyy-MM-dd HH:mm z", Locale.US)
        )
        val baseIdentity = if (Regex("\\b(yourself|who are you|what are you|what model|your model|trained|trauned)\\b", RegexOption.IGNORE_CASE).containsMatchIn(userPrompt)) {
            "You are CogoPro v2.0, an on-device AI assistant running PrismML Ternary Bonsai 2 (2B, Qwen3.5-2B) via Rust + C++. Current local time: $nowStr. Answer concisely."
        } else {
            "You are CogoPro, a concise AI assistant. Current time: $nowStr. " +
                "For greetings or simple questions, reply naturally in 1-2 short sentences without lists. " +
                "When explaining topics, specs, or steps, use clean markdown bullets (- **Label:** fact). " +
                "Never mention the current time, date, or model name unless asked."
        }
        val sys = if (!searchContext.isNullOrBlank()) {
            "$baseIdentity\n" +
                "Answer directly using these verified facts without claiming you lack real-time access:\n$searchContext"
        } else {
            baseIdentity
        }

        val promptBuilder = StringBuilder()
        promptBuilder.append("<|im_start|>system\n").append(sys).append("<|im_end|>\n")

        // Sliding window of up to 6 recent valid turns (~1800 chars max) so session memory persists cleanly
        val recent = priorHistory
            .filter {
                it.text.isNotBlank() &&
                    it.text != "..." &&
                    !it.text.startsWith("Searching web") &&
                    !it.text.startsWith("Generation failed")
            }
            .takeLast(6)

        val selectedReversed = mutableListOf<ChatMessage>()
        var charBudget = 1800
        for (msg in recent.asReversed()) {
            val clippedLen = msg.text.length.coerceAtMost(500)
            if (charBudget - clippedLen < 0 && selectedReversed.isNotEmpty()) break
            charBudget -= clippedLen
            selectedReversed.add(msg)
        }

        for (msg in selectedReversed.asReversed()) {
            val role = if (msg.isUser) "user" else "assistant"
            val body = if (msg.text.length > 500) msg.text.take(500) + "..." else msg.text
            promptBuilder.append("<|im_start|>").append(role).append("\n")
                .append(body).append("<|im_end|>\n")
        }

        promptBuilder.append("<|im_start|>user\n").append(userPrompt).append("<|im_end|>\n")
        promptBuilder.append("<|im_start|>assistant\n<think>\n\n</think>\n\n")
        return promptBuilder.toString()
    }

    private suspend fun saveScaledImageToCache(uri: Uri, filename: String, maxDim: Int): String? =
        withContext(Dispatchers.IO) {
            try {
                val resolver = getApplication<Application>().contentResolver
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }

                var sampleSize = 1
                val longest = maxOf(bounds.outWidth, bounds.outHeight)
                while (longest / sampleSize > maxDim * 2) {
                    sampleSize *= 2
                }

                val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                val decoded = resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                } ?: return@withContext copyUriToCache(uri, filename)

                val w = decoded.width
                val h = decoded.height
                val scale = if (maxOf(w, h) > maxDim) maxDim.toFloat() / maxOf(w, h) else 1f
                val finalBmp = if (scale < 1f) {
                    Bitmap.createScaledBitmap(
                        decoded,
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1),
                        true
                    ).also { if (it !== decoded) decoded.recycle() }
                } else {
                    decoded
                }

                val dest = File(getApplication<Application>().filesDir, filename)
                FileOutputStream(dest).use { out ->
                    finalBmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
                }
                finalBmp.recycle()
                dest.absolutePath
            } catch (_: Exception) {
                copyUriToCache(uri, filename)
            }
        }

    private suspend fun copyUriToCache(uri: Uri, filename: String): String? = withContext(Dispatchers.IO) {
        try {
            val dest = File(getApplication<Application>().filesDir, filename)
            getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            dest.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    override fun onCleared() {
        super.onCleared()
        engine.release()
    }
}

package com.cogopro.v2.engine

import android.content.Context
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class StreamMetrics(
    val ttftMs: Int,
    val tokensPerSecond: Double,
    val tokenCount: Int,
    val backendInfo: String
)

sealed class StreamEvent {
    data class Token(val text: String) : StreamEvent()
    data class Metrics(val metrics: StreamMetrics) : StreamEvent()
    data class Error(val message: String) : StreamEvent()
    data class Done(val stopReason: String) : StreamEvent()
}

class NativeBonsaiEngine(private val context: Context) {

    interface TokenCallback {
        fun onToken(piece: String)
        fun onMetrics(ttftMs: Int, tokensPerSec: Double, tokenCount: Float)
        fun onComplete(stopReason: String)
    }

    companion object {
        init {
            System.loadLibrary("cogopro_native")
        }

        @JvmStatic
        external fun nativeInit(
            modelPath: String,
            mmprojPath: String?,
            threads: Int,
            contextSize: Int
        ): Boolean

        @JvmStatic
        external fun nativeGenerateStream(
            prompt: String,
            imagePath: String?,
            callback: TokenCallback
        ): Int

        @JvmStatic
        external fun nativeStop()

        @JvmStatic
        external fun nativeRelease()

        @JvmStatic
        external fun nativeGetBackendInfo(): String
    }

    private val loadMutex = Mutex()

    private val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    private val _backendStatus = MutableStateFlow("Not loaded")
    val backendStatus: StateFlow<String> = _backendStatus.asStateFlow()

    var activeModelName: String? = null
        private set

    var hasVision: Boolean = false
        private set

    suspend fun autoLoadModel(): Boolean = withContext(Dispatchers.IO) {
        loadMutex.withLock {
            if (_isLoaded.value) return@withLock true
            val (modelFile, mmprojFile) = findGgufFiles()
            if (modelFile == null) {
                _backendStatus.value = "Model not downloaded yet"
                _isLoaded.value = false
                return@withLock false
            }
            loadModelInternal(modelFile.absolutePath, mmprojFile?.absolutePath)
        }
    }

    suspend fun loadModel(modelPath: String, mmprojPath: String? = null): Boolean = withContext(Dispatchers.IO) {
        loadMutex.withLock {
            loadModelInternal(modelPath, mmprojPath)
        }
    }

    private fun loadModelInternal(modelPath: String, mmprojPath: String?): Boolean {
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 6)
        _backendStatus.value = "Loading ${File(modelPath).name}..."
        val ok = nativeInit(modelPath, mmprojPath, threads, 3072)
        _isLoaded.value = ok
        if (ok) {
            activeModelName = File(modelPath).name
            hasVision = !mmprojPath.isNullOrBlank()
            _backendStatus.value = nativeGetBackendInfo()
        } else {
            _backendStatus.value = "Failed to load ${File(modelPath).name}"
        }
        return ok
    }

    fun generateStream(prompt: String, imagePath: String? = null): Flow<StreamEvent> = channelFlow {
        if (!_isLoaded.value) {
            val loaded = autoLoadModel()
            if (!loaded) {
                send(StreamEvent.Error("No Bonsai .gguf model loaded. Tap Load Model or place a .gguf file in Downloads."))
                return@channelFlow
            }
        }

        val backend = nativeGetBackendInfo()
        val eventChannel = Channel<StreamEvent>(Channel.UNLIMITED)

        val pumpJob = launch {
            for (event in eventChannel) {
                send(event)
            }
        }

        try {
            val rc = withContext(Dispatchers.IO) {
                nativeGenerateStream(
                    prompt,
                    imagePath,
                    object : TokenCallback {
                        override fun onToken(piece: String) {
                            eventChannel.trySend(StreamEvent.Token(piece))
                        }

                        override fun onMetrics(ttftMs: Int, tokensPerSec: Double, tokenCount: Float) {
                            val roundedTps = String.format(Locale.US, "%.1f", tokensPerSec).toDouble()
                            eventChannel.trySend(
                                StreamEvent.Metrics(
                                    StreamMetrics(
                                        ttftMs = ttftMs,
                                        tokensPerSecond = roundedTps,
                                        tokenCount = tokenCount.toInt(),
                                        backendInfo = backend
                                    )
                                )
                            )
                        }

                        override fun onComplete(stopReason: String) {
                            eventChannel.trySend(StreamEvent.Done(stopReason))
                        }
                    }
                )
            }

            if (rc != 0) {
                eventChannel.trySend(StreamEvent.Error("Generation failed (native code $rc)"))
            }
        } finally {
            nativeStop()
            eventChannel.close()
            pumpJob.join()
        }
    }

    fun stop() {
        nativeStop()
    }

    fun release() {
        nativeRelease()
        _isLoaded.value = false
    }

    private fun findGgufFiles(): Pair<File?, File?> {
        val dirs = listOfNotNull(
            context.filesDir,
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        )
        val allGguf = dirs.flatMap { dir ->
            dir.listFiles()?.filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) }
                ?: emptyList()
        }

        val mmproj = allGguf.firstOrNull { it.name.contains("mmproj", ignoreCase = true) }
        val model = allGguf
            .filterNot { it.name.contains("mmproj", ignoreCase = true) }
            .sortedByDescending { it.name.contains("bonsai", ignoreCase = true) }
            .firstOrNull { it.length() > 10_000_000 }

        return Pair(model, mmproj)
    }
}

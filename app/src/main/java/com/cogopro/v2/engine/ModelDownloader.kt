package com.cogopro.v2.engine

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

sealed class DownloadState {
    data object Idle : DownloadState()
    data class Downloading(
        val label: String,
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val percent: Int
    ) : DownloadState()

    data object Completed : DownloadState()
    data class Error(val message: String) : DownloadState()
}

object ModelDownloader {

    const val MODEL_FILENAME = "Ternary-Bonsai-2-2B-PQ2_0.gguf"
    const val MMPROJ_FILENAME = "Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf"

    private const val MODEL_URL =
        "https://huggingface.co/prism-ml/Ternary-Bonsai-2-2B-gguf/resolve/main/Ternary-Bonsai-2-2B-PQ2_0.gguf"
    private const val MMPROJ_URL =
        "https://huggingface.co/prism-ml/Ternary-Bonsai-2-2B-gguf/resolve/main/Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf"

    fun downloadBonsai(context: Context, includeVision: Boolean): Flow<DownloadState> = flow {
        try {
            val modelDest = File(context.filesDir, MODEL_FILENAME)
            if (!modelDest.exists() || modelDest.length() < 100_000_000L) {
                downloadFileResumable(
                    urlStr = MODEL_URL,
                    destFile = modelDest,
                    label = "Downloading Bonsai 2B (493 MB)"
                ) { done, total, pct ->
                    emit(DownloadState.Downloading("Downloading Bonsai 2B", done, total, pct))
                }
            }

            if (includeVision) {
                val mmprojDest = File(context.filesDir, MMPROJ_FILENAME)
                if (!mmprojDest.exists() || mmprojDest.length() < 100_000_000L) {
                    downloadFileResumable(
                        urlStr = MMPROJ_URL,
                        destFile = mmprojDest,
                        label = "Downloading Vision Pack (348 MB)"
                    ) { done, total, pct ->
                        emit(DownloadState.Downloading("Downloading Vision Pack", done, total, pct))
                    }
                }
            }

            emit(DownloadState.Completed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            emit(DownloadState.Error(e.message ?: "Download failed"))
        }
    }.flowOn(Dispatchers.IO)

    private suspend inline fun downloadFileResumable(
        urlStr: String,
        destFile: File,
        label: String,
        crossinline onProgress: suspend (Long, Long, Int) -> Unit
    ) {
        val partFile = File(destFile.parentFile, "${destFile.name}.part")
        val existingBytes = if (partFile.exists()) partFile.length() else 0L

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 30000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "CogoProV2/2.0 (Android)")
                if (existingBytes > 0L) {
                    setRequestProperty("Range", "bytes=$existingBytes-")
                }
            }

            val code = conn.responseCode
            val isResumed = (code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L)
            if (code !in 200..299 && code != HttpURLConnection.HTTP_PARTIAL) {
                throw IllegalStateException("HTTP $code while $label")
            }

            val contentLen = conn.contentLengthLong
            val totalBytes = if (isResumed && contentLen > 0) existingBytes + contentLen else contentLen
            var downloaded = if (isResumed) existingBytes else 0L

            onProgress(downloaded, totalBytes, computePercent(downloaded, totalBytes))

            conn.inputStream.use { input ->
                FileOutputStream(partFile, isResumed).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastEmitMs = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= 180L) {
                            lastEmitMs = now
                            onProgress(downloaded, totalBytes, computePercent(downloaded, totalBytes))
                        }
                    }
                    output.flush()
                }
            }

            onProgress(downloaded, totalBytes, 100)
            if (destFile.exists()) destFile.delete()
            if (!partFile.renameTo(destFile)) {
                partFile.copyTo(destFile, overwrite = true)
                partFile.delete()
            }
        } finally {
            conn?.disconnect()
        }
    }

    private fun computePercent(done: Long, total: Long): Int {
        if (total <= 0L) return 0
        return ((done * 100L) / total).toInt().coerceIn(0, 100)
    }
}

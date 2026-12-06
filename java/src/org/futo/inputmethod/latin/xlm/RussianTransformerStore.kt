package org.futo.inputmethod.latin.xlm

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.uix.getSetting
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

enum class RussianTransformerVariant(
    val id: String,
    val fileName: String,
    val modelNameKey: String,
    val url: String,
    val approxBytes: Long,
    val approxMb: Int
) {
    Q8_0(
        id = "Q8_0",
        fileName = "ru_keyboard_Q8_0.gguf",
        modelNameKey = "ru_keyboard_Q8_0",
        url = "https://huggingface.co/soKKett/futo-keyboard-lm-ru/resolve/main/ru_keyboard_Q8_0.gguf",
        approxBytes = 39_651_392L,
        approxMb = 38
    ),
    Q6_K(
        id = "Q6_K",
        fileName = "ru_keyboard_Q6_K.gguf",
        modelNameKey = "ru_keyboard_Q6_K",
        url = "https://huggingface.co/soKKett/futo-keyboard-lm-ru/resolve/main/ru_keyboard_Q6_K.gguf",
        approxBytes = 30_850_368L,
        approxMb = 30
    );

    companion object {
        fun fromModelName(name: String?): RussianTransformerVariant? =
            entries.firstOrNull { it.modelNameKey == name }

        fun fromFile(file: File): RussianTransformerVariant? =
            entries.firstOrNull { it.fileName == file.name }
    }
}

sealed class RussianTransformerDownloadState {
    data object Idle : RussianTransformerDownloadState()
    data class Downloading(
        val variant: RussianTransformerVariant,
        val progressPercent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : RussianTransformerDownloadState()
    data class Validating(val variant: RussianTransformerVariant) : RussianTransformerDownloadState()
    data class Error(val variant: RussianTransformerVariant, val reason: String) : RussianTransformerDownloadState()
}

object RussianTransformerStore {
    private const val TAG = "RussianTransformerStore"
    private const val MIN_VALID_SIZE_BYTES = 1_000_000L
    private const val TARGET_LANGUAGE = "ru"

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<RussianTransformerDownloadState>(RussianTransformerDownloadState.Idle)
    val state: StateFlow<RussianTransformerDownloadState> = _state.asStateFlow()

    private val _filesRevision = MutableStateFlow(0)
    val filesRevision: StateFlow<Int> = _filesRevision.asStateFlow()

    private val downloadGeneration = AtomicInteger(0)
    private var downloadJob: Job? = null

    fun modelFile(context: Context, variant: RussianTransformerVariant): File {
        return File(ModelPaths.getModelDirectory(context.applicationContext), variant.fileName)
    }

    fun isVariantDownloaded(context: Context, variant: RussianTransformerVariant): Boolean {
        val file = modelFile(context, variant)
        return file.isFile && file.length() >= MIN_VALID_SIZE_BYTES
    }

    fun getActiveModelNameFromOptions(options: Set<String>): String? {
        return options.firstOrNull { it.startsWith("$TARGET_LANGUAGE:") }
            ?.split(":", limit = 2)
            ?.getOrNull(1)
    }

    fun getActiveVariant(context: Context, options: Set<String>): RussianTransformerVariant? {
        val activeName = getActiveModelNameFromOptions(options) ?: return null
        val variant = RussianTransformerVariant.fromModelName(activeName) ?: return null
        return if (isVariantDownloaded(context, variant)) variant else null
    }

    fun startDownload(context: Context, variant: RussianTransformerVariant) {
        val appCtx = context.applicationContext
        synchronized(this) {
            if (downloadJob?.isActive == true) {
                return
            }
            val target = modelFile(appCtx, variant)
            if (target.isFile && target.length() >= MIN_VALID_SIZE_BYTES && validateAndActivateBlocking(appCtx, variant, target) == null) {
                _filesRevision.value += 1
                _state.value = RussianTransformerDownloadState.Idle
                return
            }
            val gen = downloadGeneration.incrementAndGet()
            _state.value = RussianTransformerDownloadState.Downloading(variant, 0, 0L, variant.approxBytes)
            downloadJob = appScope.launch {
                runDownload(appCtx, variant, gen)
            }
        }
    }

    fun cancelDownload(context: Context) {
        val appCtx = context.applicationContext
        synchronized(this) {
            downloadGeneration.incrementAndGet()
            downloadJob?.cancel()
            downloadJob = null
        }
        val dir = ModelPaths.getModelDirectory(appCtx)
        RussianTransformerVariant.entries.forEach { v ->
            File(dir, "${v.fileName}.part").delete()
        }
        _state.value = RussianTransformerDownloadState.Idle
    }

    fun activateVariant(context: Context, variant: RussianTransformerVariant) {
        val appCtx = context.applicationContext
        appScope.launch {
            val file = modelFile(appCtx, variant)
            if (!file.isFile || file.length() < MIN_VALID_SIZE_BYTES) {
                _state.value = RussianTransformerDownloadState.Error(
                    variant,
                    appCtx.getString(R.string.ru_lm_error_file_missing)
                )
                return@launch
            }
            val error = validateAndActivate(appCtx, variant, file)
            if (error != null) {
                _state.value = RussianTransformerDownloadState.Error(variant, error)
            } else {
                _filesRevision.value += 1
                _state.value = RussianTransformerDownloadState.Idle
            }
        }
    }

    fun deleteVariant(context: Context, variant: RussianTransformerVariant) {
        val appCtx = context.applicationContext
        val cur = _state.value
        if (cur is RussianTransformerDownloadState.Downloading && cur.variant == variant) {
            cancelDownload(appCtx)
        } else if (cur is RussianTransformerDownloadState.Error && cur.variant == variant) {
            _state.value = RussianTransformerDownloadState.Idle
        }
        appScope.launch {
            val file = modelFile(appCtx, variant)
            val activeName = getActiveModelNameFromOptions(appCtx.getSetting(MODEL_OPTION_KEY))
            if (file.exists()) {
                file.delete()
            }
            File(file.parentFile, "${variant.fileName}.part").delete()
            if (activeName == variant.modelNameKey) {
                ModelPaths.clearModelOption(appCtx, TARGET_LANGUAGE)
            } else {
                ModelPaths.signalReloadModels()
            }
            _filesRevision.value += 1
        }
    }

    fun clearActiveCustomModel(context: Context) {
        val appCtx = context.applicationContext
        appScope.launch {
            ModelPaths.clearModelOption(appCtx, TARGET_LANGUAGE)
            _filesRevision.value += 1
        }
    }

    private suspend fun runDownload(
        context: Context,
        variant: RussianTransformerVariant,
        gen: Int
    ) {
        val target = modelFile(context, variant)
        val dir = target.parentFile
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            if (downloadGeneration.get() == gen) {
                _state.value = RussianTransformerDownloadState.Error(
                    variant,
                    context.getString(R.string.ru_lm_error_storage)
                )
            }
            return
        }

        try {
            val ok = downloadFile(variant, target, gen)
            if (!ok) {
                if (downloadGeneration.get() == gen) {
                    _state.value = RussianTransformerDownloadState.Error(
                        variant,
                        context.getString(R.string.ru_lm_error_network)
                    )
                }
                return
            }

            if (downloadGeneration.get() != gen) return
            _state.value = RussianTransformerDownloadState.Validating(variant)

            val validationError = validateAndActivate(context, variant, target)
            if (downloadGeneration.get() != gen) return

            if (validationError != null) {
                target.delete()
                _filesRevision.value += 1
                _state.value = RussianTransformerDownloadState.Error(variant, validationError)
            } else {
                _filesRevision.value += 1
                _state.value = RussianTransformerDownloadState.Idle
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Download failed for ${variant.fileName}", t)
            if (downloadGeneration.get() == gen) {
                _state.value = RussianTransformerDownloadState.Error(
                    variant,
                    t.message ?: context.getString(R.string.ru_lm_error_network)
                )
            }
        }
    }

    private fun validateAndActivateBlocking(
        context: Context,
        variant: RussianTransformerVariant,
        file: File
    ): String? {
        return kotlinx.coroutines.runBlocking {
            validateAndActivate(context, variant, file)
        }
    }

    private suspend fun validateAndActivate(
        context: Context,
        variant: RussianTransformerVariant,
        file: File
    ): String? {
        if (!ModelPaths.isGgufMagic(file)) {
            return context.getString(R.string.ru_lm_error_invalid_gguf)
        }
        val details = try {
            ModelInfoLoader(name = variant.modelNameKey, path = file).loadDetails()
        } catch (t: Throwable) {
            Log.w(TAG, "loadDetails failed for ${file.name}", t)
            null
        } ?: return context.getString(R.string.ru_lm_error_metadata)

        if (details.isUnsupported() || ModelPaths.getUnsupportedFeatures(details).isNotEmpty()) {
            return context.getString(R.string.ru_lm_error_unsupported)
        }

        ModelPaths.updateModelOption(context, TARGET_LANGUAGE, file)
        return null
    }

    private fun downloadFile(
        variant: RussianTransformerVariant,
        target: File,
        gen: Int
    ): Boolean {
        var currentUrl = variant.url
        var redirects = 0
        var connection: HttpURLConnection? = null
        try {
            while (true) {
                connection?.disconnect()
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "FUTO-Keyboard-RU-LM/1.0")
                }
                connection = conn
                val status = conn.responseCode
                if (status in 300..308 && status != 304) {
                    val loc = conn.getHeaderField("Location")
                    if (loc.isNullOrBlank() || redirects >= 6) {
                        Log.w(TAG, "Too many or empty redirects ($status) for $currentUrl")
                        return false
                    }
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    redirects++
                    continue
                }
                if (status !in 200..299) {
                    Log.w(TAG, "HTTP $status for $currentUrl")
                    return false
                }
                break
            }

            val conn = connection ?: return false
            val serverLength = conn.contentLengthLong
            val expectedTotal = if (serverLength > 0L) serverLength else variant.approxBytes

            val partial = File(target.parentFile, "${target.name}.part")
            var lastEmitAt = 0L
            BufferedInputStream(conn.inputStream, 65536).use { input ->
                FileOutputStream(partial).use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        if (downloadGeneration.get() != gen) {
                            partial.delete()
                            return false
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        total += read
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastEmitAt >= 120L) {
                            lastEmitAt = now
                            val pct = ((total * 100L) / expectedTotal.coerceAtLeast(1L))
                                .toInt()
                                .coerceIn(0, 100)
                            _state.value = RussianTransformerDownloadState.Downloading(
                                variant = variant,
                                progressPercent = pct,
                                downloadedBytes = total,
                                totalBytes = expectedTotal
                            )
                        }
                    }
                    if (total < MIN_VALID_SIZE_BYTES) {
                        Log.w(TAG, "Downloaded file too small for ${target.name}: $total")
                        partial.delete()
                        return false
                    }
                    if (serverLength > 0L && total != serverLength) {
                        Log.w(TAG, "Size mismatch for ${target.name}: $total != $serverLength")
                        partial.delete()
                        return false
                    }
                    _state.value = RussianTransformerDownloadState.Downloading(
                        variant = variant,
                        progressPercent = 100,
                        downloadedBytes = total,
                        totalBytes = total
                    )
                }
            }
            if (target.exists()) {
                target.delete()
            }
            return partial.renameTo(target)
        } catch (t: Throwable) {
            Log.w(TAG, "Error downloading ${variant.url}", t)
            return false
        } finally {
            connection?.disconnect()
        }
    }

    fun formatMb(bytes: Long): String {
        val mb = (bytes + 500_000L) / 1_000_000L
        return "$mb MB"
    }
}

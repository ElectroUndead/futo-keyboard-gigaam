package org.futo.voiceinput.shared.gigaam

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

sealed class GigaAmModelState {
    data object NotDownloaded : GigaAmModelState()
    data class Downloading(
        val progressPercent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : GigaAmModelState()
    data object Loading : GigaAmModelState()
    data object Ready : GigaAmModelState()
    data class Error(val reason: String) : GigaAmModelState()
}

object GigaAmModelStore {
    private const val TAG = "GigaAmModelStore"

    const val MODEL_NAME = "sherpa-onnx-nemo-transducer-punct-giga-am-v4-ru-en-2026-11-28"
    const val SHARED_ROOT_FOLDER_NAME = "GigaAM"
    const val SHARED_ROOT_DISPLAY_PATH = "/sdcard/GigaAM"
    private const val PREFS_NAME = "gigaam_shared_storage"
    private const val PREF_KEY_SHARED_STORAGE = "pref_gigaam_shared_storage"
    private const val MODEL_BASE_URL =
        "https://huggingface.co/Dmitriy-yiu/$MODEL_NAME/resolve/c31066d47cb52bca492b1f770c087fe95cdbe913/"

    private val MODEL_FILES = arrayOf(
        "encoder.int8.onnx",
        "decoder.onnx",
        "joiner.onnx",
        "tokens.txt"
    )
    private val MODEL_SIZES = longArrayOf(
        240_077_125L,
        4_600_143L,
        2_712_927L,
        9_982L
    )
    val TOTAL_BYTES: Long = MODEL_SIZES.sum()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val workerDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "gigaam-worker").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val _state = MutableStateFlow<GigaAmModelState>(GigaAmModelState.NotDownloaded)
    val state: StateFlow<GigaAmModelState> = _state.asStateFlow()

    private val downloadGeneration = AtomicInteger(0)
    private var downloadJob: Job? = null

    @Volatile
    private var recognizer: OfflineRecognizer? = null

    fun isSharedStorageEnabled(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_KEY_SHARED_STORAGE, false)
    }

    fun setSharedStorageEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(PREF_KEY_SHARED_STORAGE, enabled)
            .apply()
    }

    fun hasSharedStorageAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Environment.isExternalStorageManager()
            } catch (_: Throwable) {
                false
            }
        } else {
            try {
                context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                    PackageManager.PERMISSION_GRANTED &&
                    context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
                    PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
        }
    }

    fun sharedRootDir(): File? {
        return try {
            if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) {
                return null
            }
            val ext = Environment.getExternalStorageDirectory() ?: return null
            File(ext, SHARED_ROOT_FOLDER_NAME)
        } catch (_: Throwable) {
            null
        }
    }

    fun sharedModelDir(): File? {
        val root = sharedRootDir() ?: return null
        return File(root, MODEL_NAME)
    }

    fun privateModelDir(context: Context): File {
        return File(context.applicationContext.filesDir, "gigaam4/$MODEL_NAME")
    }

    fun isSharedStorageActive(context: Context): Boolean {
        return isSharedStorageEnabled(context) && hasSharedStorageAccess(context) && sharedRootDir() != null
    }

    fun buildManageAllFilesIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        }
    }

    private fun isDirComplete(dir: File?): Boolean {
        if (dir == null || !dir.isDirectory) return false
        for (i in MODEL_FILES.indices) {
            val file = File(dir, MODEL_FILES[i])
            if (!file.isFile || file.length() != MODEL_SIZES[i]) {
                return false
            }
        }
        return true
    }

    fun modelDir(context: Context): File {
        val priv = privateModelDir(context)
        if (isSharedStorageActive(context)) {
            val shared = sharedModelDir()
            if (shared != null) {
                if (isDirComplete(shared)) return shared
                if (isDirComplete(priv)) return priv
                return shared
            }
        }
        return priv
    }

    fun downloadTargetDir(context: Context): File {
        if (isSharedStorageActive(context)) {
            val shared = sharedModelDir()
            if (shared != null) return shared
        }
        return privateModelDir(context)
    }

    fun isModelDownloaded(context: Context): Boolean {
        return isDirComplete(modelDir(context))
    }

    fun syncSharedStorage(context: Context) {
        val appCtx = context.applicationContext
        if (!isSharedStorageActive(appCtx)) {
            refreshState(appCtx)
            return
        }
        appScope.launch(workerDispatcher) {
            val shared = sharedModelDir() ?: return@launch
            val priv = privateModelDir(appCtx)
            if (shared.absolutePath == priv.absolutePath) {
                refreshState(appCtx)
                return@launch
            }
            if (isDirComplete(shared)) {
                if (priv.exists()) {
                    releaseRecognizerInternal()
                    priv.deleteRecursively()
                    File(appCtx.filesDir, "gigaam4").takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
                    Log.i(TAG, "Removed duplicate private GigaAM v4; using shared $shared")
                }
            } else if (isDirComplete(priv)) {
                if ((shared.exists() || shared.mkdirs()) && copyDirAtomically(priv, shared)) {
                    releaseRecognizerInternal()
                    priv.deleteRecursively()
                    File(appCtx.filesDir, "gigaam4").takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
                    Log.i(TAG, "Migrated GigaAM v4 to shared $shared")
                }
            }
            refreshState(appCtx)
        }
    }

    private fun copyDirAtomically(srcDir: File, dstDir: File): Boolean {
        for (i in MODEL_FILES.indices) {
            val name = MODEL_FILES[i]
            val expected = MODEL_SIZES[i]
            val src = File(srcDir, name)
            val dst = File(dstDir, name)
            if (!src.isFile || src.length() != expected) return false
            if (dst.isFile && dst.length() == expected) continue
            val part = File(dstDir, "$name.futo.part")
            try {
                FileInputStream(src).use { input ->
                    FileOutputStream(part).use { output ->
                        val buf = ByteArray(65536)
                        var copied = 0L
                        while (true) {
                            val r = input.read(buf)
                            if (r == -1) break
                            output.write(buf, 0, r)
                            copied += r
                        }
                        if (copied != expected) {
                            part.delete()
                            return false
                        }
                    }
                }
                if (dst.exists() && dst.length() != expected) {
                    dst.delete()
                }
                if (!part.renameTo(dst)) {
                    val ok = dst.isFile && dst.length() == expected
                    part.delete()
                    if (!ok) return false
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed migrating $name to shared folder", t)
                part.delete()
                return false
            }
        }
        return isDirComplete(dstDir)
    }

    fun refreshState(context: Context) {
        val cur = _state.value
        if (cur is GigaAmModelState.Downloading || cur is GigaAmModelState.Loading) {
            return
        }
        _state.value = if (isModelDownloaded(context)) {
            GigaAmModelState.Ready
        } else {
            GigaAmModelState.NotDownloaded
        }
    }

    fun startDownload(context: Context) {
        val appCtx = context.applicationContext
        synchronized(this) {
            if (downloadJob?.isActive == true) {
                return
            }
            if (isModelDownloaded(appCtx)) {
                _state.value = GigaAmModelState.Ready
                return
            }
            val gen = downloadGeneration.incrementAndGet()
            _state.value = GigaAmModelState.Downloading(0, 0L, TOTAL_BYTES)
            downloadJob = appScope.launch {
                runDownload(appCtx, gen)
            }
        }
    }

    fun cancelDownload(context: Context) {
        synchronized(this) {
            downloadGeneration.incrementAndGet()
            downloadJob?.cancel()
            downloadJob = null
        }
        for (dir in listOfNotNull(downloadTargetDir(context), privateModelDir(context))) {
            if (dir.isDirectory) {
                MODEL_FILES.forEach { name ->
                    File(dir, "$name.part").delete()
                    File(dir, "$name.futo.part").delete()
                }
            }
        }
        _state.value = if (isModelDownloaded(context)) {
            GigaAmModelState.Ready
        } else {
            GigaAmModelState.NotDownloaded
        }
    }

    fun deleteModel(context: Context) {
        val appCtx = context.applicationContext
        cancelDownload(appCtx)
        appScope.launch(workerDispatcher) {
            releaseRecognizerInternal()
            val priv = privateModelDir(appCtx)
            if (priv.exists()) {
                priv.deleteRecursively()
            }
            if (isSharedStorageActive(appCtx)) {
                val shared = sharedModelDir()
                if (shared != null && shared.exists()) {
                    shared.deleteRecursively()
                }
                sharedRootDir()?.takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
            }
            _state.value = GigaAmModelState.NotDownloaded
        }
    }

    suspend fun obtainRecognizer(context: Context): OfflineRecognizer? {
        val appCtx = context.applicationContext
        return withContext(workerDispatcher) {
            obtainRecognizerInternal(appCtx)
        }
    }

    suspend fun preload(context: Context) {
        val appCtx = context.applicationContext
        withContext(workerDispatcher) {
            if (isModelDownloaded(appCtx)) {
                obtainRecognizerInternal(appCtx)
            }
        }
    }

    suspend fun releaseRecognizer() {
        withContext(workerDispatcher) {
            releaseRecognizerInternal()
        }
    }

    private fun obtainRecognizerInternal(context: Context): OfflineRecognizer? {
        recognizer?.let { return it }
        val dir = modelDir(context)
        if (!isModelDownloaded(context)) {
            return null
        }
        return try {
            val transducer = OfflineTransducerModelConfig().apply {
                encoder = File(dir, "encoder.int8.onnx").absolutePath
                decoder = File(dir, "decoder.onnx").absolutePath
                joiner = File(dir, "joiner.onnx").absolutePath
            }
            val model = OfflineModelConfig().apply {
                this.transducer = transducer
                tokens = File(dir, "tokens.txt").absolutePath
                numThreads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
                modelType = "nemo_transducer"
            }
            val config = OfflineRecognizerConfig().apply {
                modelConfig = model
            }
            val t0 = SystemClock.elapsedRealtime()
            val created = OfflineRecognizer(null, config)
            recognizer = created
            Log.i(TAG, "GigaAM v4 recognizer loaded in ${SystemClock.elapsedRealtime() - t0} ms")
            created
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize GigaAM v4 OfflineRecognizer", t)
            null
        }
    }

    private fun releaseRecognizerInternal() {
        recognizer?.let {
            try {
                it.release()
            } catch (_: Throwable) {
            }
            recognizer = null
        }
    }

    private suspend fun runDownload(context: Context, gen: Int) {
        val dir = downloadTargetDir(context)
        if (!dir.exists() && !dir.mkdirs()) {
            if (downloadGeneration.get() == gen) {
                _state.value = GigaAmModelState.Error("Cannot create model directory")
            }
            return
        }

        try {
            var doneBefore = 0L
            for (i in MODEL_FILES.indices) {
                if (downloadGeneration.get() != gen) return
                val fileName = MODEL_FILES[i]
                val expected = MODEL_SIZES[i]
                val target = File(dir, fileName)
                if (target.isFile && target.length() == expected) {
                    doneBefore += expected
                    val pct = ((doneBefore * 100L) / TOTAL_BYTES).toInt().coerceIn(0, 100)
                    _state.value = GigaAmModelState.Downloading(pct, doneBefore, TOTAL_BYTES)
                    continue
                }
                val ok = downloadFile(
                    urlString = MODEL_BASE_URL + fileName,
                    target = target,
                    expectedBytes = expected,
                    doneBefore = doneBefore,
                    gen = gen
                )
                if (!ok) {
                    if (downloadGeneration.get() == gen) {
                        _state.value = GigaAmModelState.Error("Failed to download $fileName")
                    }
                    return
                }
                doneBefore += expected
            }

            if (downloadGeneration.get() != gen) return
            _state.value = GigaAmModelState.Loading
            val loaded = withContext(workerDispatcher) {
                releaseRecognizerInternal()
                obtainRecognizerInternal(context)
            }
            if (downloadGeneration.get() != gen) return
            _state.value = if (loaded != null) {
                GigaAmModelState.Ready
            } else {
                GigaAmModelState.Error("Model downloaded, but failed to load into sherpa-onnx")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "GigaAM v4 download failed", t)
            if (downloadGeneration.get() == gen) {
                _state.value = GigaAmModelState.Error(t.message ?: "Download error")
            }
        }
    }

    private fun downloadFile(
        urlString: String,
        target: File,
        expectedBytes: Long,
        doneBefore: Long,
        gen: Int
    ): Boolean {
        var currentUrl = urlString
        var redirects = 0
        var connection: HttpURLConnection? = null
        try {
            while (true) {
                connection?.disconnect()
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "FUTO-Keyboard-GigaAM/1.0")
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
            val partial = File(target.parentFile, "${target.name}.futo.part")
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
                            val downloaded = doneBefore + total
                            val pct = ((downloaded * 100L) / TOTAL_BYTES).toInt().coerceIn(0, 100)
                            _state.value = GigaAmModelState.Downloading(pct, downloaded, TOTAL_BYTES)
                        }
                    }
                    if (expectedBytes > 0L && total != expectedBytes) {
                        Log.w(TAG, "Size mismatch for ${target.name}: $total != $expectedBytes")
                        partial.delete()
                        return false
                    }
                }
            }
            if (target.exists() && target.length() != expectedBytes) {
                target.delete()
            }
            if (partial.renameTo(target)) return true
            val ok = target.isFile && (expectedBytes <= 0L || target.length() == expectedBytes)
            partial.delete()
            return ok
        } catch (t: Throwable) {
            Log.w(TAG, "Error downloading $urlString", t)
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

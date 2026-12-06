package org.futo.voiceinput.shared.gigaam

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.SensorPrivacyManager
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.MicrophoneDirection
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.LifecycleCoroutineScope
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.futo.voiceinput.shared.types.MagnitudeState
import org.futo.voiceinput.shared.ui.MicrophoneDeviceState
import java.util.Locale
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

interface GigaAmRecognizerListener {
    fun onRecordingStarted(device: MicrophoneDeviceState)
    fun onMagnitudeUpdated(magnitude: Float, state: MagnitudeState)
    fun onPartialResult(text: String)
    fun onProcessing()
    fun onFinished(text: String)
    fun onCancelled()
    fun onModelError()
}

data class GigaAmRecordingOptions(
    val preferBluetoothMic: Boolean,
    val requestAudioFocus: Boolean,
    val canExpandSpace: Boolean,
    val useVadAutoStop: Boolean,
    val voiceCommandsEnabled: Boolean
)

class GigaAmAudioRecognizer(
    private val context: Context,
    private val lifecycleScope: LifecycleCoroutineScope,
    private val listener: GigaAmRecognizerListener,
    private val options: GigaAmRecordingOptions
) {
    companion object {
        private const val TAG = "GigaAmAudioRecognizer"
        private const val SAMPLE_RATE = 16_000
        private const val MIN_AUDIO_SAMPLES = SAMPLE_RATE / 5
        private const val SEGMENT_SAMPLES = 18 * SAMPLE_RATE
        private const val PARTIAL_INTERVAL_MS = 450L
        private const val SILENCE_TIMEOUT_MS = 2_500L
        private const val MAX_RECORD_EXPANDABLE_MS = 10L * 60L * 1000L
        private const val MAX_RECORD_FIXED_MS = 30L * 1000L
        private const val SPEECH_RMS_THRESHOLD = 380.0
        private const val BORDERLINE_RMS_HALLUCINATION_CEILING = 550.0
    }

    private val pcmLock = Any()
    private var pcm = ShortArray(SAMPLE_RATE * 30)
    private var pcmLength = 0

    @Volatile
    private var isRecording = false

    @Volatile
    private var isCancelled = false

    @Volatile
    private var speechSeen = false

    @Volatile
    private var lastLoudAt = 0L

    @Volatile
    private var peakRms = 0.0

    private var recorder: AudioRecord? = null
    private var readerThread: Thread? = null
    private var decodeJob: Job? = null
    private var finishJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null

    private var doneSamples = 0
    private var doneText = ""

    @SuppressLint("MissingPermission")
    fun start() {
        isCancelled = false
        val device = try {
            startRecorderInternal(options.preferBluetoothMic)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start AudioRecord", t)
            clearCommunicationDevice()
            listener.onCancelled()
            return
        }

        focusAudio()
        listener.onRecordingStarted(device)

        decodeJob = lifecycleScope.launch {
            runLiveDecodeLoop()
        }
    }

    fun finish() {
        if (!isRecording) return
        val audio = stopRecorderInternal(discard = false)
        decodeJob?.cancel()
        unfocusAudio()
        clearCommunicationDevice()

        listener.onProcessing()
        finishJob = lifecycleScope.launch {
            val finalText = withContext(GigaAmModelStore.workerDispatcher) {
                decodeFinalAudio(audio)
            }
            if (!isCancelled) {
                listener.onFinished(finalText)
            }
        }
    }

    fun cancel() {
        isCancelled = true
        decodeJob?.cancel()
        finishJob?.cancel()
        stopRecorderInternal(discard = true)
        unfocusAudio()
        clearCommunicationDevice()
        listener.onCancelled()
    }

    @SuppressLint("MissingPermission")
    private fun startRecorderInternal(preferBluetoothMic: Boolean): MicrophoneDeviceState {
        stopRecorderInternal(discard = true)
        val btInfo = setCommunicationDevice(preferBluetoothMic)

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE)

        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("AudioRecord failed to initialize")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            record.setPreferredMicrophoneDirection(MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER)
        }

        synchronized(pcmLock) {
            if (pcm.size < SAMPLE_RATE * 30) {
                pcm = ShortArray(SAMPLE_RATE * 30)
            }
            pcmLength = 0
        }
        speechSeen = false
        lastLoudAt = 0L
        peakRms = 0.0

        record.startRecording()
        recorder = record
        isRecording = true

        readerThread = Thread({ readPcmLoop(record) }, "gigaam-pcm").apply { start() }

        return MicrophoneDeviceState(
            bluetoothAvailable = btInfo.first || isBluetoothAvailable(),
            bluetoothActive = btInfo.first,
            bluetoothPreferredByUser = options.preferBluetoothMic,
            setBluetooth = { preferBt ->
                if (isRecording) {
                    val newState = try {
                        restartRecorderPreservingPcm(preferBt)
                    } catch (_: Throwable) {
                        null
                    }
                    if (newState != null) {
                        listener.onRecordingStarted(newState)
                    }
                }
            },
            deviceName = btInfo.second
        )
    }

    @SuppressLint("MissingPermission")
    private fun restartRecorderPreservingPcm(preferBluetoothMic: Boolean): MicrophoneDeviceState {
        isRecording = false
        recorder?.let {
            try { it.stop() } catch (_: Throwable) {}
            try { it.release() } catch (_: Throwable) {}
        }
        recorder = null
        try { readerThread?.join(300) } catch (_: InterruptedException) {}
        readerThread = null

        val btInfo = setCommunicationDevice(preferBluetoothMic)
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("AudioRecord failed to re-initialize")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            record.setPreferredMicrophoneDirection(MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER)
        }
        record.startRecording()
        recorder = record
        isRecording = true
        readerThread = Thread({ readPcmLoop(record) }, "gigaam-pcm").apply { start() }
        return MicrophoneDeviceState(
            bluetoothAvailable = btInfo.first || isBluetoothAvailable(),
            bluetoothActive = btInfo.first,
            bluetoothPreferredByUser = preferBluetoothMic,
            setBluetooth = { nextBt ->
                if (isRecording) {
                    val updated = try { restartRecorderPreservingPcm(nextBt) } catch (_: Throwable) { null }
                    if (updated != null) listener.onRecordingStarted(updated)
                }
            },
            deviceName = btInfo.second
        )
    }

    private fun readPcmLoop(record: AudioRecord) {
        val chunk = ShortArray(1600)
        val startMs = SystemClock.elapsedRealtime()
        var lastLevelAt = 0L
        var anyNoiseAtAll = false
        val canMicBeBlocked = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                (context.getSystemService(SensorPrivacyManager::class.java) as SensorPrivacyManager)
                    .supportsSensorToggle(SensorPrivacyManager.Sensors.MICROPHONE)
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }
        val maxRecordMs = if (options.canExpandSpace) MAX_RECORD_EXPANDABLE_MS else MAX_RECORD_FIXED_MS
        val maxFixedSamples = SAMPLE_RATE * 30

        while (isRecording && recorder === record) {
            val n = record.read(chunk, 0, chunk.size)
            if (n <= 0) {
                if (n < 0) break
                continue
            }

            var sumSq = 0.0
            var reachedFixedCap = false
            val currentSamples: Int
            synchronized(pcmLock) {
                val needed = pcmLength + n
                if (!options.canExpandSpace && needed > maxFixedSamples) {
                    val toCopy = (maxFixedSamples - pcmLength).coerceAtLeast(0)
                    for (i in 0 until toCopy) {
                        val s = chunk[i]
                        pcm[pcmLength + i] = s
                        sumSq += (s.toDouble() * s.toDouble())
                    }
                    pcmLength += toCopy
                    reachedFixedCap = true
                } else {
                    if (needed > pcm.size) {
                        pcm = pcm.copyOf(maxOf(needed, pcm.size * 2))
                    }
                    for (i in 0 until n) {
                        val s = chunk[i]
                        pcm[pcmLength + i] = s
                        sumSq += (s.toDouble() * s.toDouble())
                    }
                    pcmLength = needed
                }
                currentSamples = pcmLength
            }

            val rms = sqrt(sumSq / n.coerceAtLeast(1))
            val now = SystemClock.elapsedRealtime()
            if (rms > peakRms) peakRms = rms

            // Ignore first 600ms so start sound doesn't falsely trigger speech detection
            val startSoundPassed = currentSamples > (SAMPLE_RATE * 0.6)
            if (startSoundPassed && rms > SPEECH_RMS_THRESHOLD) {
                speechSeen = true
                lastLoudAt = now
            }
            if (rms > 3.5) {
                anyNoiseAtAll = true
            }

            if (now - lastLevelAt >= 60L) {
                lastLevelAt = now
                val normalizedRms = (rms / Short.MAX_VALUE.toDouble()).toFloat()
                val magnitude = (1.0f - 0.1f.pow(24.0f * normalizedRms)).coerceIn(0f, 1f)
                val micBlocked = !anyNoiseAtAll && canMicBeBlocked && currentSamples > 2 * SAMPLE_RATE
                val magState = when {
                    speechSeen -> MagnitudeState.TALKING
                    micBlocked -> MagnitudeState.MIC_MAY_BE_BLOCKED
                    else -> MagnitudeState.NOT_TALKED_YET
                }
                lifecycleScope.launch(Dispatchers.Main) {
                    if (isRecording) {
                        listener.onMagnitudeUpdated(magnitude, magState)
                    }
                }
            }

            if (reachedFixedCap || now - startMs >= maxRecordMs) {
                lifecycleScope.launch(Dispatchers.Main) {
                    finish()
                }
                break
            }
        }
    }

    private fun stopRecorderInternal(discard: Boolean): ShortArray {
        isRecording = false
        val record = recorder
        recorder = null
        if (record != null) {
            try { record.stop() } catch (_: Throwable) {}
            try { record.release() } catch (_: Throwable) {}
        }
        val thread = readerThread
        readerThread = null
        if (thread != null) {
            try { thread.join(500) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        synchronized(pcmLock) {
            if (discard) {
                pcmLength = 0
                return ShortArray(0)
            }
            val copy = pcm.copyOf(pcmLength)
            pcmLength = 0
            return copy
        }
    }

    private suspend fun runLiveDecodeLoop() {
        val recognizer = withContext(GigaAmModelStore.workerDispatcher) {
            doneSamples = 0
            doneText = ""
            GigaAmModelStore.obtainRecognizer(context)
        }
        if (recognizer == null && isRecording) {
            withContext(Dispatchers.Main) {
                if (isRecording) {
                    cancel()
                    listener.onModelError()
                }
            }
            return
        }

        while (lifecycleScope.isActive && isRecording && !isCancelled) {
            val t0 = SystemClock.elapsedRealtime()
            if (recognizer != null && speechSeen) {
                val snapshot: ShortArray? = synchronized(pcmLock) {
                    if (pcmLength >= doneSamples + SAMPLE_RATE / 4) {
                        pcm.copyOf(pcmLength)
                    } else {
                        null
                    }
                }
                if (snapshot != null) {
                    val partial = withContext(GigaAmModelStore.workerDispatcher) {
                        try {
                            finalizeSegments(recognizer, snapshot, snapshot.size)
                            val tail = decodeRange(recognizer, snapshot, doneSamples, snapshot.size)
                            join(doneText, tail)
                        } catch (t: Throwable) {
                            Log.w(TAG, "Partial decode failed", t)
                            ""
                        }
                    }
                    if (isRecording && !isCancelled && partial.isNotEmpty()
                        && !isBorderlineSilenceHallucination(partial, peakRms)
                    ) {
                        val processed = GigaAmTextProcessor.processText(partial, options.voiceCommandsEnabled)
                        if (processed.isNotEmpty()) {
                            withContext(Dispatchers.Main) {
                                if (isRecording && !isCancelled) {
                                    listener.onPartialResult(processed)
                                }
                            }
                        }
                    }
                }
            }

            if (shouldAutoStopOnSilence()) {
                withContext(Dispatchers.Main) {
                    finish()
                }
                return
            }

            val waitMs = PARTIAL_INTERVAL_MS - (SystemClock.elapsedRealtime() - t0)
            if (waitMs > 0) {
                delay(waitMs)
            }
        }
    }

    private fun shouldAutoStopOnSilence(): Boolean {
        if (!options.useVadAutoStop || !speechSeen || lastLoudAt <= 0L) {
            return false
        }
        val count = synchronized(pcmLock) { pcmLength }
        return count >= SAMPLE_RATE / 2 && (SystemClock.elapsedRealtime() - lastLoudAt) >= SILENCE_TIMEOUT_MS
    }

    private suspend fun decodeFinalAudio(audio: ShortArray): String {
        if (audio.size < MIN_AUDIO_SAMPLES) return ""
        val effectivePeakRms = maxOf(peakRms, computePeakRms(audio))
        if (!speechSeen && effectivePeakRms <= SPEECH_RMS_THRESHOLD) {
            return ""
        }
        val recognizer = GigaAmModelStore.obtainRecognizer(context) ?: return ""
        return try {
            finalizeSegments(recognizer, audio, audio.size)
            val tail = decodeRange(recognizer, audio, doneSamples, audio.size)
            val raw = join(doneText, tail)
            if (isBorderlineSilenceHallucination(raw, effectivePeakRms)) {
                ""
            } else {
                GigaAmTextProcessor.processText(raw, options.voiceCommandsEnabled)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Final decode failed", t)
            ""
        }
    }

    private fun finalizeSegments(r: OfflineRecognizer, audio: ShortArray, count: Int) {
        while (count - doneSamples > SEGMENT_SAMPLES) {
            val cut = quietestPoint(
                audio,
                doneSamples + SEGMENT_SAMPLES - 5 * SAMPLE_RATE,
                doneSamples + SEGMENT_SAMPLES
            )
            doneText = join(doneText, decodeRange(r, audio, doneSamples, cut))
            doneSamples = cut
        }
    }

    private fun quietestPoint(audio: ShortArray, from: Int, to: Int): Int {
        val win = SAMPLE_RATE / 10
        var best = to
        var bestEnergy = Double.MAX_VALUE
        var p = from.coerceAtLeast(0)
        while (p + win <= to) {
            var e = 0.0
            for (i in p until p + win) {
                val v = audio[i].toDouble()
                e += v * v
            }
            if (e < bestEnergy) {
                bestEnergy = e
                best = p + win / 2
            }
            p += win / 2
        }
        return best
    }

    private fun decodeRange(r: OfflineRecognizer, audio: ShortArray, from: Int, to: Int): String {
        val len = to - from
        if (len < MIN_AUDIO_SAMPLES) return ""
        val samples = FloatArray(len) { i -> audio[from + i] / 32768.0f }
        val stream = r.createStream()
        return try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            r.decode(stream)
            r.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    private fun join(a: String, b: String): String {
        return "$a $b".trim().replace(Regex("\\s+"), " ")
    }

    private fun computePeakRms(audio: ShortArray): Double {
        if (audio.isEmpty()) return 0.0
        val window = min(SAMPLE_RATE / 10, audio.size)
        val step = maxOf(1, window / 2)
        var maxRms = 0.0
        var start = 0
        while (start + window <= audio.size) {
            val rms = windowRms(audio, start, start + window)
            if (rms > maxRms) maxRms = rms
            start += step
        }
        val tailStart = (audio.size - window).coerceAtLeast(0)
        return maxOf(maxRms, windowRms(audio, tailStart, audio.size))
    }

    private fun windowRms(audio: ShortArray, from: Int, to: Int): Double {
        val len = to - from
        if (len <= 0) return 0.0
        var sum = 0L
        for (i in from until to) {
            val s = audio[i].toLong()
            sum += s * s
        }
        return sqrt(sum.toDouble() / len)
    }

    private fun isBorderlineSilenceHallucination(rawText: String, sessionPeakRms: Double): Boolean {
        if (sessionPeakRms >= BORDERLINE_RMS_HALLUCINATION_CEILING) return false
        val normalized = rawText.replace(Regex("[^\\p{L}\\p{N}]"), "").trim().lowercase(Locale.ROOT)
        return normalized == "ok" || normalized == "okay"
    }

    private fun focusAudio() {
        unfocusAudio()
        if (!options.requestAudioFocus) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE).build()
                audioManager.requestAudioFocus(focusRequest!!)
            }
        } catch (_: Throwable) {
        }
    }

    private fun unfocusAudio() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                focusRequest = null
            }
        } catch (_: Throwable) {
        }
    }

    private fun isBluetoothAvailable(): Boolean {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                return audioManager.availableCommunicationDevices.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                }
            }
        } catch (_: Throwable) {
        }
        return false
    }

    private fun setCommunicationDevice(preferBluetoothMic: Boolean): Pair<Boolean, String> {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val devices = audioManager.availableCommunicationDevices
                if (devices.isEmpty()) return Pair(false, "")
                val tgtDevice =
                    devices.firstOrNull { preferBluetoothMic && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                        ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                        ?: devices.firstOrNull { it.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                        ?: devices.first()
                return if (!audioManager.setCommunicationDevice(tgtDevice)) {
                    audioManager.clearCommunicationDevice()
                    Pair(false, "")
                } else {
                    Pair(tgtDevice.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO, tgtDevice.productName.toString())
                }
            }
        } catch (_: Throwable) {
        }
        return Pair(false, "")
    }

    private fun clearCommunicationDevice() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                audioManager.clearCommunicationDevice()
            }
        } catch (_: Throwable) {
        }
    }
}

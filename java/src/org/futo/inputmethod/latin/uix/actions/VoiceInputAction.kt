package org.futo.inputmethod.latin.uix.actions

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.uix.ANIMATE_BUBBLE
import org.futo.inputmethod.latin.uix.AUDIO_FOCUS
import org.futo.inputmethod.latin.uix.Action
import org.futo.inputmethod.latin.uix.ActionWindow
import org.futo.inputmethod.latin.uix.CAN_EXPAND_SPACE
import org.futo.inputmethod.latin.uix.CloseResult
import org.futo.inputmethod.latin.uix.DISALLOW_SYMBOLS
import org.futo.inputmethod.latin.uix.ENABLE_SOUND
import org.futo.inputmethod.latin.uix.GIGAAM_VOICE_COMMANDS
import org.futo.inputmethod.latin.uix.KeyboardManagerForAction
import org.futo.inputmethod.latin.uix.PREFER_BLUETOOTH
import org.futo.inputmethod.latin.uix.PersistentActionState
import org.futo.inputmethod.latin.uix.ResourceHelper
import org.futo.inputmethod.latin.uix.USE_GIGAAM_FOR_ENGLISH
import org.futo.inputmethod.latin.uix.USE_GIGAAM_FOR_RUSSIAN
import org.futo.inputmethod.latin.uix.USE_PERSONAL_DICT
import org.futo.inputmethod.latin.uix.USE_VAD_AUTOSTOP
import org.futo.inputmethod.latin.uix.getSetting
import org.futo.inputmethod.latin.uix.setSetting
import org.futo.inputmethod.latin.uix.settings.SettingsActivity
import org.futo.inputmethod.latin.uix.theme.Typography
import org.futo.inputmethod.latin.uix.utils.ModelOutputSanitizer
import org.futo.inputmethod.latin.xlm.UserDictionaryObserver
import org.futo.inputmethod.updates.openURI
import org.futo.voiceinput.shared.ModelDoesNotExistException
import org.futo.voiceinput.shared.RecognizerView
import org.futo.voiceinput.shared.RecognizerViewListener
import org.futo.voiceinput.shared.RecognizerViewSettings
import org.futo.voiceinput.shared.RecordingSettings
import org.futo.voiceinput.shared.SoundPlayer
import org.futo.voiceinput.shared.gigaam.GigaAmAudioRecognizer
import org.futo.voiceinput.shared.gigaam.GigaAmModelState
import org.futo.voiceinput.shared.gigaam.GigaAmModelStore
import org.futo.voiceinput.shared.gigaam.GigaAmRecognizerListener
import org.futo.voiceinput.shared.gigaam.GigaAmRecordingOptions
import org.futo.voiceinput.shared.types.Language
import org.futo.voiceinput.shared.types.MagnitudeState
import org.futo.voiceinput.shared.types.ModelLoader
import org.futo.voiceinput.shared.types.getLanguageFromWhisperString
import org.futo.voiceinput.shared.ui.InnerRecognize
import org.futo.voiceinput.shared.ui.MicrophoneDeviceState
import org.futo.voiceinput.shared.ui.RecognizeLoadingCircle
import org.futo.voiceinput.shared.ui.RecognizeMicError
import org.futo.voiceinput.shared.whisper.DecodingConfiguration
import org.futo.voiceinput.shared.whisper.ModelManager
import org.futo.voiceinput.shared.whisper.MultiModelRunConfiguration
import java.util.Locale

val SystemVoiceInputAction = Action(
    icon = R.drawable.mic_fill,
    name = R.string.action_system_voice_input_title,
    simplePressImpl = { it, _ ->
        it.triggerSystemVoiceInput()
    },
    persistentState = null,
    windowImpl = null,
    shownInEditor = false
)


@Composable
fun NoModelInstalled(locale: Locale) {
    val context = LocalContext.current
    Box(modifier = Modifier
        .fillMaxSize()
        .clickable(
            enabled = true,
            onClickLabel = null,
            onClick = {
                context.openURI("https://keyboard.futo.tech/voice-input-models", true)
            },
            role = null,
            indication = null,
            interactionSource = remember { MutableInteractionSource() })) {
        Text(
            stringResource(
                R.string.action_voice_input_no_model_for_language_x_installed,
                locale.getDisplayName(locale)
            ), modifier = Modifier
                .align(Alignment.Center)
                .padding(8.dp), textAlign = TextAlign.Center)
    }
}

class VoiceInputPersistentState(val manager: KeyboardManagerForAction) : PersistentActionState {
    val modelManager = ModelManager(manager.getContext())
    val soundPlayer = SoundPlayer(manager.getContext())
    val userDictionaryObserver = UserDictionaryObserver(manager.getContext())

    override suspend fun cleanUp() {
        modelManager.cleanUp()
        GigaAmModelStore.releaseRecognizer()
    }

    override fun close() {
        runBlocking {
            modelManager.cleanUp()
            GigaAmModelStore.releaseRecognizer()
        }
        userDictionaryObserver.unregister()
    }
}

private class GigaAmVoiceInputActionWindow(
    val manager: KeyboardManagerForAction,
    val state: VoiceInputPersistentState
) : ActionWindow(), GigaAmRecognizerListener {
    private val context = manager.getContext()
    private val inputTransaction = manager.createInputTransaction()

    private val shouldPlaySounds = context.getSetting(ENABLE_SOUND)
    private val animateBubble = context.getSetting(ANIMATE_BUBBLE)

    private enum class UiStage {
        NeedModel,
        NeedPermission,
        Loading,
        Recording,
        Processing,
        ModelError
    }

    private val uiStage = mutableStateOf(UiStage.Loading)
    private val magnitudeState = mutableFloatStateOf(0.0f)
    private val magStatusState = mutableStateOf(MagnitudeState.NOT_TALKED_YET)
    private val deviceState = mutableStateOf(
        MicrophoneDeviceState(
            bluetoothAvailable = false,
            bluetoothActive = false,
            bluetoothPreferredByUser = false,
            setBluetooth = {},
            deviceName = ""
        )
    )

    private var recognizer: GigaAmAudioRecognizer? = null
    private var started = false
    private var wasFinished = false
    private var cancelPlayed = false

    init {
        GigaAmModelStore.refreshState(context)
        if (GigaAmModelStore.isModelDownloaded(context)) {
            startIfPermitted()
        } else {
            uiStage.value = UiStage.NeedModel
        }
    }

    private fun startIfPermitted() {
        if (started) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            uiStage.value = UiStage.NeedPermission
            return
        }
        started = true
        uiStage.value = UiStage.Loading
        val options = GigaAmRecordingOptions(
            preferBluetoothMic = context.getSetting(PREFER_BLUETOOTH),
            requestAudioFocus = context.getSetting(AUDIO_FOCUS),
            canExpandSpace = context.getSetting(CAN_EXPAND_SPACE),
            useVadAutoStop = context.getSetting(USE_VAD_AUTOSTOP),
            voiceCommandsEnabled = context.getSetting(GIGAAM_VOICE_COMMANDS)
        )
        val rec = GigaAmAudioRecognizer(
            context = context,
            lifecycleScope = manager.getLifecycleScope(),
            listener = this,
            options = options
        )
        recognizer = rec
        rec.start()
    }

    private fun openMicPermissionActivity() {
        val intent = Intent().apply {
            setClassName(context, "org.futo.inputmethod.latin.MicPermissionActivity")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        context.startActivity(intent)
        manager.closeActionWindow()
    }

    @Composable
    override fun windowName(): String {
        return stringResource(R.string.action_voice_input_title)
    }

    @Composable
    override fun WindowContents(keyboardShown: Boolean) {
        val modelState by GigaAmModelStore.state.collectAsState()

        LaunchedEffect(modelState) {
            if (modelState is GigaAmModelState.Ready && !started) {
                startIfPermitted()
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .let {
                    if (uiStage.value == UiStage.Recording) {
                        it.clickable(
                            enabled = true,
                            onClickLabel = null,
                            onClick = { recognizer?.finish() },
                            role = null,
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() }
                        )
                    } else {
                        it
                    }
                }
                .semantics(mergeDescendants = true) {
                    traversalIndex = -1.0f
                }
        ) {
            when (uiStage.value) {
                UiStage.NeedModel -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = stringResource(R.string.gigaam_section_title),
                            style = Typography.Heading.RegularMl,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))

                        when (val ms = modelState) {
                            is GigaAmModelState.NotDownloaded -> {
                                Text(
                                    text = stringResource(R.string.gigaam_action_need_download),
                                    style = Typography.SmallMl,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.Center) {
                                    Button(onClick = { GigaAmModelStore.startDownload(context) }) {
                                        Text(stringResource(R.string.gigaam_btn_download))
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    TextButton(onClick = {
                                        SettingsActivity.openToNavDest(context, "voiceInput")
                                    }) {
                                        Text(stringResource(R.string.gigaam_btn_settings))
                                    }
                                }
                            }

                            is GigaAmModelState.Downloading -> {
                                Text(
                                    text = stringResource(
                                        R.string.gigaam_model_status_downloading,
                                        ms.progressPercent,
                                        GigaAmModelStore.formatMb(ms.downloadedBytes),
                                        GigaAmModelStore.formatMb(ms.totalBytes)
                                    ),
                                    style = Typography.SmallMl,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                LinearProgressIndicator(
                                    progress = { (ms.progressPercent / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedButton(onClick = { GigaAmModelStore.cancelDownload(context) }) {
                                    Text(stringResource(R.string.gigaam_btn_cancel))
                                }
                            }

                            is GigaAmModelState.Loading -> {
                                Text(
                                    text = stringResource(R.string.gigaam_model_status_loading),
                                    style = Typography.SmallMl,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }

                            is GigaAmModelState.Error -> {
                                Text(
                                    text = stringResource(R.string.gigaam_model_status_error, ms.reason),
                                    style = Typography.SmallMl,
                                    color = MaterialTheme.colorScheme.error,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.Center) {
                                    Button(onClick = { GigaAmModelStore.startDownload(context) }) {
                                        Text(stringResource(R.string.gigaam_btn_retry))
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    TextButton(onClick = {
                                        SettingsActivity.openToNavDest(context, "voiceInput")
                                    }) {
                                        Text(stringResource(R.string.gigaam_btn_settings))
                                    }
                                }
                            }

                            is GigaAmModelState.Ready -> {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    RecognizeLoadingCircle(
                                        text = stringResource(org.futo.voiceinput.shared.R.string.initializing)
                                    )
                                }
                            }
                        }
                    }
                }

                UiStage.NeedPermission -> {
                    Column(modifier = Modifier.align(Alignment.Center)) {
                        RecognizeMicError(openSettings = { openMicPermissionActivity() })
                    }
                }

                UiStage.Loading -> {
                    Column(modifier = Modifier.align(Alignment.Center)) {
                        RecognizeLoadingCircle(
                            text = stringResource(org.futo.voiceinput.shared.R.string.initializing)
                        )
                    }
                }

                UiStage.Recording -> {
                    InnerRecognize(
                        magnitude = magnitudeState,
                        state = magStatusState,
                        device = deviceState
                    )
                }

                UiStage.Processing -> {
                    Column(modifier = Modifier.align(Alignment.Center)) {
                        RecognizeLoadingCircle(
                            text = stringResource(org.futo.voiceinput.shared.R.string.processing)
                        )
                    }
                }

                UiStage.ModelError -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable {
                                SettingsActivity.openToNavDest(context, "voiceInput")
                            }
                    ) {
                        Text(
                            text = stringResource(org.futo.voiceinput.shared.R.string.model_load_error),
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(8.dp),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }

    override fun close(): CloseResult {
        inputTransaction.cancel()
        recognizer?.cancel()
        recognizer = null
        return CloseResult.Default
    }

    override fun onRecordingStarted(device: MicrophoneDeviceState) {
        if (shouldPlaySounds) {
            state.soundPlayer.playStartSound()
        }
        magnitudeState.floatValue = 0.0f
        magStatusState.value = MagnitudeState.NOT_TALKED_YET
        deviceState.value = device
        uiStage.value = UiStage.Recording

        if (device.bluetoothAvailable) {
            manager.getLifecycleScope().launch {
                context.setSetting(PREFER_BLUETOOTH, device.bluetoothActive)
            }
        }
    }

    override fun onMagnitudeUpdated(magnitude: Float, state: MagnitudeState) {
        if (animateBubble) {
            magnitudeState.floatValue = magnitude
        }
        magStatusState.value = state
        if (uiStage.value == UiStage.Loading) {
            uiStage.value = UiStage.Recording
        }
    }

    override fun onPartialResult(text: String) {
        val sanitized = ModelOutputSanitizer.sanitize(text, inputTransaction.textContext)
        inputTransaction.updatePartial(sanitized)
    }

    override fun onProcessing() {
        uiStage.value = UiStage.Processing
    }

    override fun onFinished(text: String) {
        wasFinished = true
        val sanitized = ModelOutputSanitizer.sanitize(text, inputTransaction.textContext)
        inputTransaction.commit(sanitized)
        if (text.isNotEmpty()) {
            manager.announce(text)
        }
        manager.closeActionWindow()
    }

    override fun onCancelled() {
        if (!wasFinished) {
            if (shouldPlaySounds && !cancelPlayed) {
                state.soundPlayer.playCancelSound()
                cancelPlayed = true
            }
            inputTransaction.cancel()
        }
    }

    override fun onModelError() {
        uiStage.value = UiStage.ModelError
    }
}

private class VoiceInputActionWindow(
    val manager: KeyboardManagerForAction, val state: VoiceInputPersistentState,
    val model: ModelLoader, val locales: List<Locale>
) : ActionWindow(), RecognizerViewListener {
    val context = manager.getContext()

    private var shouldPlaySounds: Boolean = false
    private fun loadSettings(): RecognizerViewSettings {
        val enableSound = context.getSetting(ENABLE_SOUND)
        val verboseFeedback = false//context.getSetting(VERBOSE_PROGRESS)
        val disallowSymbols = context.getSetting(DISALLOW_SYMBOLS)
        val useBluetoothAudio = context.getSetting(PREFER_BLUETOOTH)
        val requestAudioFocus = context.getSetting(AUDIO_FOCUS)
        val canExpandSpace = context.getSetting(CAN_EXPAND_SPACE)
        val useVAD = context.getSetting(USE_VAD_AUTOSTOP)
        val usePersonalDict = context.getSetting(USE_PERSONAL_DICT)
        val animateBubble = context.getSetting(ANIMATE_BUBBLE)

        val primaryModel = model
        val languageSpecificModels = mutableMapOf<Language, ModelLoader>()
        val allowedLanguages = locales.mapNotNull { getLanguageFromWhisperString(it.language) }.toSet()
        val glossary = if(usePersonalDict) {
            state.userDictionaryObserver.getWords(locales).filter { it.shortcut.isNullOrEmpty() }.map { it.word }
        } else {
            emptyList()
        }

        shouldPlaySounds = enableSound

        return RecognizerViewSettings(
            shouldShowInlinePartialResult = false,
            shouldShowVerboseFeedback = verboseFeedback,
            shouldAnimateBubble = animateBubble,
            modelRunConfiguration = MultiModelRunConfiguration(
                primaryModel = primaryModel,
                languageSpecificModels = languageSpecificModels
            ),
            decodingConfiguration = DecodingConfiguration(
                glossary = glossary,
                languages = allowedLanguages,
                suppressSymbols = disallowSymbols
            ),
            recordingConfiguration = RecordingSettings(
                preferBluetoothMic = useBluetoothAudio,
                requestAudioFocus = requestAudioFocus,
                canExpandSpace = canExpandSpace,
                useVADAutoStop = useVAD
            )
        )
    }

    private var recognizerView: MutableState<RecognizerView?> = mutableStateOf(null)
    private var modelException: MutableState<ModelDoesNotExistException?> = mutableStateOf(null)

    private val initJob = manager.getLifecycleScope().launch(Dispatchers.Default) {
        yield()
        val settings = loadSettings()

        yield()
        val recognizerView = try {
            RecognizerView(
                context = manager.getContext(),
                listener = this@VoiceInputActionWindow,
                settings = settings,
                lifecycleScope = manager.getLifecycleScope(),
                modelManager = state.modelManager
            )
        } catch(e: ModelDoesNotExistException) {
            modelException.value = e
            return@launch
        }

        this@VoiceInputActionWindow.recognizerView.value = recognizerView

        //yield()
        recognizerView.reset()

        //yield()
        recognizerView.start()
    }

    private var inputTransaction = manager.createInputTransaction()

    @Composable
    private fun ModelDownloader(modelException: ModelDoesNotExistException) {
        NoModelInstalled(locales.firstOrNull() ?: Locale.ROOT)
    }

    @Composable
    override fun windowName(): String {
        return stringResource(R.string.action_voice_input_title)
    }

    @Composable
    override fun WindowContents(keyboardShown: Boolean) {
        Box(modifier = Modifier
            .fillMaxSize()
            .clickable(
                enabled = true,
                onClickLabel = null,
                onClick = { recognizerView.value?.finish() },
                role = null,
                indication = null,
                interactionSource = remember { MutableInteractionSource() })
            .semantics(mergeDescendants = true) {
                traversalIndex = -1.0f
            }) {
            Box(modifier = Modifier.align(Alignment.Center)) {
                when {
                    modelException.value != null -> ModelDownloader(modelException.value!!)
                    recognizerView.value != null -> recognizerView.value!!.Content()
                }
            }
        }
    }

    override fun close(): CloseResult {
        inputTransaction.cancel()
        runBlocking { initJob.cancelAndJoin() }
        recognizerView.value?.cancel()
        state.modelManager.cancelAll()
        return CloseResult.Default
    }

    private var wasFinished = false
    private var cancelPlayed = false
    override fun cancelled() {
        if (!wasFinished) {
            if (shouldPlaySounds && !cancelPlayed) {
                state.soundPlayer.playCancelSound()
                cancelPlayed = true
            }
            inputTransaction.cancel()
        }
    }

    override fun recordingStarted(device: MicrophoneDeviceState) {
        if (shouldPlaySounds) {
            state.soundPlayer.playStartSound()
        }

        // Only set the setting if bluetooth is available, else it would reset the setting
        // every time it's used without a bluetooth device connected.
        if(device.bluetoothAvailable) {
            manager.getLifecycleScope().launch {
                context.setSetting(PREFER_BLUETOOTH, device.bluetoothActive)
            }
        }
    }

    override fun finished(result: String) {
        wasFinished = true

        manager.getLifecycleScope().launch(Dispatchers.Main) {
            val sanitized = ModelOutputSanitizer.sanitize(result, inputTransaction.textContext)
            inputTransaction.commit(sanitized)
            manager.announce(result)
            manager.closeActionWindow()
        }
    }

    override fun partialResult(result: String) {
        manager.getLifecycleScope().launch(Dispatchers.Main) {
            val sanitized = ModelOutputSanitizer.sanitize(result, inputTransaction.textContext)
            inputTransaction.updatePartial(sanitized)
        }
    }

    override fun requestPermission(onGranted: () -> Unit, onRejected: () -> Unit): Boolean {
        return false
    }

    override fun openSettings() {
        SettingsActivity.openToNavDest(context, "languages")
    }
}

private class VoiceInputNoModelWindow(val locale: Locale) : ActionWindow() {
    @Composable
    override fun windowName(): String {
        return stringResource(R.string.action_voice_input_title)
    }

    @Composable
    override fun WindowContents(keyboardShown: Boolean) {
        NoModelInstalled(locale)
    }
}

val VoiceInputAction = Action(icon = R.drawable.mic_fill,
    name = R.string.action_voice_input_title,
    simplePressImpl = null,
    keepScreenAwake = true,
    persistentState = { VoiceInputPersistentState(it) },
    windowImpl = { manager, persistentState ->
        val context = manager.getContext()
        val locales = manager.getActiveLocales()
        val primaryLocale = locales.firstOrNull() ?: Locale.ROOT
        val useGigaAm = (primaryLocale.language == "ru" && context.getSetting(USE_GIGAAM_FOR_RUSSIAN)) ||
            (primaryLocale.language == "en" && context.getSetting(USE_GIGAAM_FOR_ENGLISH))

        if (useGigaAm) {
            GigaAmVoiceInputActionWindow(
                manager = manager,
                state = persistentState as VoiceInputPersistentState
            )
        } else {
            val model = ResourceHelper.tryFindingVoiceInputModelForLocale(context, primaryLocale)

            if(model == null) {
                VoiceInputNoModelWindow(primaryLocale)
            } else {
                VoiceInputActionWindow(
                    manager = manager, state = persistentState as VoiceInputPersistentState,
                    locales = locales, model = model
                )
            }
        }
    }
)